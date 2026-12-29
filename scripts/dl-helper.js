#!/usr/bin/env node
/**
 * dl-helper.js —— 下载助手(PowerShell 的兜底通道)
 *
 * 为什么需要它:
 *   Windows PowerShell 5.1 的 Invoke-WebRequest 走 Schannel, 在部分受限/加固环境里
 *   TLS 握手会直接失败(报 "The underlying connection was closed" 或 SEC_E_NO_CREDENTIALS),
 *   而 Node 自带的 TLS 栈通常仍然可用。setup-toolchain.ps1 在 PowerShell 下载失败时会调用本脚本。
 *
 * 除了下载, 它还负责校验与解压:
 *   - 校验 SHA256 / SHA1(用流式哈希, 不把整个文件读进内存)
 *   - 支持 .zip 解压 + 把顶层目录"拍平"到目标目录
 *   - 支持从 XML 里按关键词提取 URL(用来拿 Google SDK 仓库里的包地址)
 *   - 支持下载 .sha256 文本并打印(用来和硬编码的校验值做二次比对)
 *
 * 用法:
 *   node dl-helper.js download --url <URL> --out <FILE> [--sha256 <HEX>] [--sha1 <HEX>] [--sha-file-from <URL>]
 *   node dl-helper.js verify   --file <FILE> [--sha256 <HEX>] [--sha1 <HEX>]
 *   node dl-helper.js unzip    --zip <FILE> --dest <DIR> [--strip-top]
 *   node dl-helper.js xmlurl   --file <XML> --contains <子串> [--windows]
 *   node dl-helper.js probe    --url <URL> [--range]
 *
 * 输出约定: 全部用 ASCII, 便于 PowerShell 5.1 按 ANSI 读取不乱码。
 * 退出码: 0 = 成功, 非 0 = 失败(并把原因写到 stderr)
 */
'use strict';

const fs = require('fs');
const path = require('path');
const https = require('https');
const http = require('http');
const crypto = require('crypto');
const zlib = require('zlib');

// ---------------------------------------------------------------------------
// 参数解析
// ---------------------------------------------------------------------------
function parseArgs(argv) {
    const out = { _: [] };
    for (let i = 0; i < argv.length; i++) {
        const a = argv[i];
        if (a.startsWith('--')) {
            const key = a.slice(2);
            const next = argv[i + 1];
            if (next === undefined || next.startsWith('--')) {
                out[key] = true;
            } else {
                out[key] = next;
                i++;
            }
        } else {
            out._.push(a);
        }
    }
    return out;
}

function die(msg, code) {
    process.stderr.write('ERROR: ' + msg + '\n');
    process.exit(code || 1);
}

function mb(n) {
    return (n / 1048576).toFixed(1) + 'MB';
}

// ---------------------------------------------------------------------------
// HTTP(S) 下载, 支持重定向 + 可选 Range(断点续传)
// ---------------------------------------------------------------------------
function openStream(url, depth, cb, rangeFrom) {
    if (depth > 6) {
        return cb(new Error('too many redirects: ' + url));
    }
    const mod = url.startsWith('http://') ? http : https;
    const headers = {
        'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) btprobe-setup/1.0',
        'Accept': '*/*'
    };
    if (rangeFrom > 0) headers['Range'] = 'bytes=' + rangeFrom + '-';
    const req = mod.get(url, { headers: headers, timeout: 60000 }, (res) => {
        if (res.statusCode >= 300 && res.statusCode < 400 && res.headers.location) {
            res.resume();
            const next = new URL(res.headers.location, url).toString();
            return openStream(next, depth + 1, cb, rangeFrom);
        }
        if (res.statusCode !== 200 && res.statusCode !== 206) {
            res.resume();
            return cb(new Error('HTTP ' + res.statusCode + ' for ' + url));
        }
        cb(null, res);
    });
    // 连接阶段超时
    req.on('timeout', () => { req.destroy(new Error('connect timeout')); });
    req.on('error', (e) => cb(e));
}

function httpText(url, cb) {
    openStream(url, 0, (err, res) => {
        if (err) return cb(err);
        let data = '';
        res.setEncoding('utf8');
        res.on('data', (c) => { data += c; });
        res.on('end', () => cb(null, data));
        res.on('error', cb);
    });
}

function shaOfFile(file, algo, cb) {
    const h = crypto.createHash(algo);
    const s = fs.createReadStream(file);
    s.on('data', (d) => h.update(d));
    s.on('end', () => cb(null, h.digest('hex').toLowerCase()));
    s.on('error', cb);
}

// ---------------------------------------------------------------------------
// 命令: download(带最多 3 次尝试 + 断点续传 + 卡死检测)
// ---------------------------------------------------------------------------
const IDLE_TIMEOUT_MS = 30000;   // 30 秒没有任何数据 -> 判定卡死, 断开重试
const MAX_ATTEMPTS = 5;

function cmdDownload(args) {
    const url = args.url;
    const out = args.out;
    if (!url || !out) die('download 需要 --url 和 --out');

    // 需要服务端提供的 sha256 时先取一次(例如 Maven/Gradle 的 .sha256 文件)
    if (args['sha-file-from']) {
        httpText(args['sha-file-from'], (e2, text) => {
            if (!e2 && text) {
                const m = text.trim().match(/[0-9a-fA-F]{64}/);
                if (m) {
                    args.sha256 = m[0].toLowerCase();
                    process.stdout.write('  sha256(server) = ' + args.sha256 + '\n');
                }
            }
            startDownload(args, url, out, 1);
        });
    } else {
        startDownload(args, url, out, 1);
    }
}

function startDownload(args, url, out, attempt) {
    const tmp = out + '.part';
    fs.mkdirSync(path.dirname(path.resolve(out)), { recursive: true });

    let have = 0;
    if (fs.existsSync(tmp)) {
        have = fs.statSync(tmp).size;
        if (have > 0) {
            process.stdout.write('  resume from ' + mb(have) + ' (attempt ' + attempt + '/' + MAX_ATTEMPTS + ')\n');
        }
    } else if (attempt > 1) {
        process.stdout.write('  retry (attempt ' + attempt + '/' + MAX_ATTEMPTS + ')\n');
    }

    const started = Date.now();
    openStream(url, 0, (err, res) => {
        if (err) return fail(err.message, args, url, out, attempt);

        // 服务端不支持 Range 却返回了 200: 必须从头写
        let append = false;
        if (have > 0) {
            if (res.statusCode === 206) {
                append = true;
            } else {
                have = 0;
                try { fs.unlinkSync(tmp); } catch (e) { /* ignore */ }
            }
        } else if (res.statusCode === 206 && have === 0) {
            append = false;
        }

        const total = parseInt(res.headers['content-length'] || '0', 10) + (append ? have : 0);
        const ws = fs.createWriteStream(tmp, append ? { flags: 'a' } : {});
        let got = append ? have : 0;
        let lastPrint = 0;
        let lastData = Date.now();
        let stalled = false;

        // 卡死检测: 连续 IDLE_TIMEOUT_MS 没有数据就主动断开(依赖下面的尝试机制重连)
        const idleTimer = setInterval(() => {
            if (Date.now() - lastData > IDLE_TIMEOUT_MS) {
                stalled = true;
                clearInterval(idleTimer);
                res.destroy(new Error('stalled: no data for ' + (IDLE_TIMEOUT_MS / 1000) + 's'));
            }
        }, 2000);

        res.on('data', (chunk) => {
            got += chunk.length;
            lastData = Date.now();
            const now = Date.now();
            if (now - lastPrint > 1500) {
                lastPrint = now;
                clearLine();
                const speed = ((got - (append ? have : 0)) / 1048576 / ((now - started) / 1000)).toFixed(1);
                process.stdout.write('  ' + mb(got) + (total ? (' / ' + mb(total)) : '')
                    + '  ' + speed + ' MB/s\r');
            }
        });
        res.pipe(ws);

        ws.on('finish', () => {
            clearInterval(idleTimer);
            clearLine();
            if (stalled) {
                return fail('stalled', args, url, out, attempt);
            }
            if (total && got < total) {
                return fail('short read (' + mb(got) + ' of ' + mb(total) + ')', args, url, out, attempt);
            }
            // --- 校验 ---
            const done = (sha256, sha1) => {
                let ok = true, why = '';
                if (args.sha256 && sha256 !== String(args.sha256).toLowerCase()) {
                    ok = false;
                    why = 'SHA256 mismatch\n  expect ' + args.sha256 + '\n  actual ' + sha256;
                }
                if (ok && args.sha1 && sha1 !== String(args.sha1).toLowerCase()) {
                    ok = false;
                    why = 'SHA1 mismatch\n  expect ' + args.sha1 + '\n  actual ' + sha1;
                }
                if (!ok) {
                    // 内容坏了: 删掉重下一次(不续传)
                    try { fs.unlinkSync(tmp); } catch (e) { /* ignore */ }
                    return fail('checksum failed\n  ' + why, args, url, out, attempt);
                }
                try { if (fs.existsSync(out)) fs.unlinkSync(out); } catch (e) { /* ignore */ }
                fs.renameSync(tmp, out);
                process.stdout.write('  [OK]   saved ' + path.basename(out) + '  ' + mb(got)
                    + '  ' + ((Date.now() - started) / 1000).toFixed(1) + 's'
                    + (args.sha256 || args.sha1 ? '  checksum verified' : '') + '\n');
            };
            if (args.sha256) shaOfFile(tmp, 'sha256', (e, h) => e ? fail(e.message, args, url, out, attempt) : done(h, ''));
            else if (args.sha1) shaOfFile(tmp, 'sha1', (e, h) => e ? fail(e.message, args, url, out, attempt) : done('', h));
            else done('', '');
        });
        ws.on('error', (e) => {
            clearInterval(idleTimer);
            fail('write failed: ' + e.message, args, url, out, attempt);
        });
        res.on('error', (e) => {
            clearInterval(idleTimer);
            fail(e.message, args, url, out, attempt);
        });
    }, have);
}

function fail(msg, args, url, out, attempt) {
    clearLine();
    process.stdout.write('  [try ' + attempt + '/' + MAX_ATTEMPTS + '] ' + msg + '\n');
    if (attempt < MAX_ATTEMPTS) {
        // 退避重试: 瞬时断流(CDN 重置连接)很快就能恢复, 连续猛冲只会连撞三次
        const wait = attempt * 3000;
        process.stdout.write('  waiting ' + (wait / 1000) + 's before retry ...\n');
        setTimeout(() => startDownload(args, url, out, attempt + 1), wait);
        return;
    }
    die('download failed after ' + MAX_ATTEMPTS + ' attempts: ' + url
        + '\n  hint: rerun the same command; the partial file is kept and the download resumes');
}

function clearLine() {
    if (process.stdout.isTTY) {
        process.stdout.clearLine(0);
        process.stdout.cursorTo(0);
    }
}

// ---------------------------------------------------------------------------
// 命令: verify
// ---------------------------------------------------------------------------
function cmdVerify(args) {
    if (!args.file) die('verify 需要 --file');
    if (!fs.existsSync(args.file)) die('file not found: ' + args.file);
    const algo = args.sha256 ? 'sha256' : (args.sha1 ? 'sha1' : null);
    if (!algo) die('verify 需要 --sha256 或 --sha1');
    const expect = String(args[algo]).toLowerCase();
    shaOfFile(args.file, algo, (err, got) => {
        if (err) die('hash failed: ' + err.message);
        if (got === expect) {
            process.stdout.write('  [OK]   ' + algo + ' verified: ' + path.basename(args.file) + '\n');
            process.exit(0);
        }
        die(algo + ' mismatch for ' + args.file + '\n  expect ' + expect + '\n  actual ' + got);
    });
}

// ---------------------------------------------------------------------------
// 命令: unzip(自带 ZIP 解析, 不依赖任何库)
// ---------------------------------------------------------------------------
function cmdUnzip(args) {
    if (!args.zip || !args.dest) die('unzip 需要 --zip 和 --dest');
    const buf = fs.readFileSync(args.zip);
    const entries = readZip(buf);
    const dest = path.resolve(args.dest);
    if (fs.existsSync(dest)) fs.rmSync(dest, { recursive: true, force: true });
    fs.mkdirSync(dest, { recursive: true });

    // 是否所有条目都在同一个顶层目录下。
    // 关键细节: Android SDK 的 zip 里根下往往还有一个 "./" 条目; 遇到这种情况
    // 就**不能**认为"只有一个顶层目录", 否则会把 android-11/ 这层剥掉导致内容全丢。
    const names = entries.map((e) => e.name).filter((n) => n !== './' && n !== '/');
    const hasRootDot = entries.some((e) => e.name === './');
    const tops = new Set();
    for (const n of names) {
        const top = n.split('/')[0];
        if (top) tops.add(top);
    }
    const singleTop = (tops.size === 1 && !hasRootDot) ? [...tops][0] : null;

    let files = 0, dirs = 0;
    for (const e of entries) {
        let name = e.name;
        // 注意: Android SDK 的 platform/build-tools 包里, 顶层有两个条目 "./" 和 "android-11/",
        // 而真正的文件全部在 android-11/ 里面 —— 这种包一旦 strip 就会把内容全丢掉。
        // 所以只在 entries 里确实"只有这一个顶层目录"时才剥离。
        if (args['strip-top'] && singleTop && name.startsWith(singleTop + '/')) {
            name = name.slice(singleTop.length + 1);
        }
        if (!name || name === './' || name === '/') continue;
        const target = path.join(dest, name);
        if (!target.startsWith(dest)) die('unsafe path in zip: ' + e.name);
        if (name.endsWith('/')) {
            fs.mkdirSync(target, { recursive: true });
            dirs++;
            continue;
        }
        fs.mkdirSync(path.dirname(target), { recursive: true });
        const data = readEntry(buf, e);
        fs.writeFileSync(target, data);
        // 尽量保留执行位(Windows 上无所谓, 但让解压结果跨平台一致)
        if ((e.externalAttrs >>> 16) & 0o111) {
            try { fs.chmodSync(target, 0o755); } catch (err) { /* ignore */ }
        }
        files++;
    }
    process.stdout.write('  [OK]   unzipped ' + files + ' files (' + dirs + ' dirs) -> ' + dest
        + (args['strip-top'] && singleTop ? '  [stripped ' + singleTop + '/]' : '') + '\n');
}

/** 读取中央目录, 返回条目列表 */
function readZip(buf) {
    // 从尾部找 End of Central Directory (0x06054b50)
    let eocd = -1;
    for (let i = buf.length - 22; i >= 0 && i > buf.length - 65558; i--) {
        if (buf.readUInt32LE(i) === 0x06054b50) { eocd = i; break; }
    }
    if (eocd < 0) die('not a zip file (EOCD not found)');
    const count = buf.readUInt16LE(eocd + 10);
    let off = buf.readUInt32LE(eocd + 16);
    const entries = [];
    for (let i = 0; i < count; i++) {
        if (buf.readUInt32LE(off) !== 0x02014b50) die('bad central directory at ' + off);
        const method = buf.readUInt16LE(off + 10);
        const compSize = buf.readUInt32LE(off + 20);
        const uncompSize = buf.readUInt32LE(off + 24);
        const nameLen = buf.readUInt16LE(off + 28);
        const extraLen = buf.readUInt16LE(off + 30);
        const commentLen = buf.readUInt16LE(off + 32);
        const externalAttrs = buf.readUInt32LE(off + 38);
        const localOff = buf.readUInt32LE(off + 42);
        const name = buf.toString('utf8', off + 46, off + 46 + nameLen);
        entries.push({ name, method, compSize, uncompSize, localOff, externalAttrs });
        off += 46 + nameLen + extraLen + commentLen;
    }
    return entries;
}

/** 解压单个条目 */
function readEntry(buf, e) {
    const off = e.localOff;
    if (buf.readUInt32LE(off) !== 0x04034b50) die('bad local header for ' + e.name);
    const nameLen = buf.readUInt16LE(off + 26);
    const extraLen = buf.readUInt16LE(off + 28);
    const start = off + 30 + nameLen + extraLen;
    const raw = buf.subarray(start, start + e.compSize);
    if (e.method === 0) return Buffer.from(raw);
    if (e.method === 8) {
        const out = zlib.inflateRawSync(raw);
        if (e.uncompSize && out.length !== e.uncompSize) {
            die('inflate size mismatch for ' + e.name + ' (' + out.length + ' != ' + e.uncompSize + ')');
        }
        return out;
    }
    die('unsupported compression method ' + e.method + ' for ' + e.name);
}

// ---------------------------------------------------------------------------
// 命令: xmlurl(从 Android SDK repository XML 里挑出某个包的下载地址)
// ---------------------------------------------------------------------------
function cmdXmlurl(args) {
    if (!args.file || !args.contains) die('xmlurl 需要 --file 和 --contains');
    const xml = fs.readFileSync(args.file, 'utf8');
    const contains = String(args.contains);
    const blocks = xml.split('<remotePackage ').slice(1);
    const found = [];
    for (const raw of blocks) {
        const block = raw.slice(0, raw.indexOf('</remotePackage>'));
        const pathAttr = (block.match(/path="([^"]+)"/) || [])[1] || '';
        if (!pathAttr.includes(contains)) continue;
        const archBlocks = block.split('<archive>').slice(1).map((s) => s.slice(0, s.indexOf('</archive>')));
        for (const a of archBlocks) {
            const os = (a.match(/<host-os>([^<]+)<\/host-os>/) || [])[1] || 'any';
            if (args.windows && os !== 'any' && os !== 'windows') continue;
            const url = (a.match(/<url>([^<]+)<\/url>/) || [])[1];
            if (!url) continue;
            found.push({
                path: pathAttr,
                os: os,
                url: url,
                sha1: (a.match(/<checksum[^>]*>([0-9a-fA-F]{40})<\/checksum>/) || [])[1] || ''
            });
        }
    }
    if (!found.length) die('no archive found for --contains ' + contains);
    // 输出成 KEY=VALUE, 便于 PowerShell 用 ConvertFrom-StringData 读
    const pick = found[0];
    process.stdout.write('PATH=' + pick.path + '\n');
    process.stdout.write('OS=' + pick.os + '\n');
    process.stdout.write('URL=' + pick.url + '\n');
    process.stdout.write('SHA1=' + pick.sha1 + '\n');
}

// ---------------------------------------------------------------------------
// 命令: probe(测试某个 URL 是否可下载, 只取前 N 字节)
// ---------------------------------------------------------------------------
function cmdProbe(args) {
    if (!args.url) die('probe 需要 --url');
    const t0 = Date.now();
    openStream(args.url, 0, (err, res) => {
        if (err) {
            process.stdout.write('PROBE FAIL ' + args.url + '  ' + err.message + '\n');
            process.exit(2);
        }
        let got = 0;
        const need = args.range ? 65536 : 0;
        res.on('data', (c) => {
            got += c.length;
            if (need && got >= need) {
                res.destroy();
                process.stdout.write('PROBE OK   ' + args.url + '  (' + mb(got) + ' in '
                    + (Date.now() - t0) + 'ms)\n');
                process.exit(0);
            }
        });
        res.on('end', () => {
            process.stdout.write('PROBE OK   ' + args.url + '  (' + mb(got) + ' in '
                + (Date.now() - t0) + 'ms)\n');
            process.exit(0);
        });
        res.on('error', (e) => die('stream error: ' + e.message));
    });
}

// ---------------------------------------------------------------------------
// main
// ---------------------------------------------------------------------------
const args = parseArgs(process.argv.slice(2));
const cmd = args._[0];
switch (cmd) {
    case 'download': cmdDownload(args); break;
    case 'verify': cmdVerify(args); break;
    case 'unzip': cmdUnzip(args); break;
    case 'xmlurl': cmdXmlurl(args); break;
    case 'probe': cmdProbe(args); break;
    default:
        die('unknown command: ' + cmd + '\n用法见文件顶部注释');
}
