import { readFile } from 'node:fs/promises';
import { basename } from 'node:path';
import { pathToFileURL } from 'node:url';

const origin = 'https://pc.woozooo.com';
const target = new URL('https://wwamg.lanzoue.com/b00ybgc8mf');

// The web interface is not a public API: task 18 resolves folder share metadata,
// and html5up accepts an ordinary single-file multipart upload.
export function createUploader({ cookie, folderId, send = fetch }) {
    if (!cookie || !/^[\x20-\x7e]+$/.test(cookie) || /^cookie:/i.test(cookie) || !cookie.includes('=')) {
        throw new Error('配置 LANZOU_COOKIE：仅填写一行 Cookie 请求头的值。');
    }
    if (!/^[1-9][0-9]*$/.test(folderId ?? '')) {
        throw new Error('配置 LANZOU_FOLDER_ID：填写目标文件夹后台的数字 ID。');
    }

    async function post(path, body, operation, timeout) {
        let response;
        try {
            response = await send(origin + path, {
                method: 'POST',
                redirect: 'manual', // Never forward the account cookie to another URL.
                headers: { Cookie: cookie, Origin: origin, Referer: origin + '/mydisk.php' },
                body,
                signal: AbortSignal.timeout(timeout),
            });
        } catch {
            throw new Error(`${operation}：无法连接蓝奏云或请求超时。`);
        }
        if (!response.ok) {
            throw new Error(`${operation}：蓝奏云返回 HTTP ${response.status}，请检查登录会话。`);
        }
        let data;
        try {
            data = await response.json();
        } catch {
            throw new Error(`${operation}：未收到有效响应，请检查 Cookie 或接口状态。`);
        }
        // Never log a raw response: folder metadata can contain a share password.
        if (String(data?.zt) === '9') throw new Error(`${operation}：蓝奏云登录会话已过期。`);
        if (String(data?.zt) !== '1') throw new Error(`${operation}：蓝奏云拒绝请求，请检查账号、目录和文件限制。`);
        return data;
    }

    async function verifyFolder() {
        const body = new URLSearchParams({ task: '18', folder_id: folderId });
        const folder = await post('/doupload.php', body, '验证目标目录失败', 20_000);
        const value = folder.info?.new_url;
        const share = typeof value === 'string' && URL.canParse(value) ? new URL(value) : null;
        // The provider can return a different Lanzou share domain for the same share code.
        if (share?.protocol !== 'https:' || share.pathname.replace(/\/$/, '') !== target.pathname) {
            throw new Error('目录 ID 与指定分享链接不匹配；未上传任何文件。');
        }
    }

    async function upload(apkPath) {
        const name = basename(apkPath ?? '');
        if (!/^ColdFront-v\d+\.\d+\.\d+(?:-rc\.\d+)?\.apk$/.test(name)) {
            throw new Error('发布 APK 的文件名不符合 ColdFront-<tag>.apk 格式。');
        }
        const apk = await readFile(apkPath).catch(() => { throw new Error('无法读取已发布的 APK。'); });
        if (!apk.length) throw new Error('发布 APK 为空。');
        await verifyFolder();

        const form = new FormData();
        for (const [key, value] of Object.entries({ task: '1', ve: '2', vie: '2', id: 'WU_FILE_0', name, folder_id_bb_n: folderId })) {
            form.set(key, value);
        }
        const file = new Blob([apk], { type: 'application/vnd.android.package-archive' });
        form.set('upload_file', file, name);
        const result = await post('/html5up.php', form, '上传 APK 失败', 240_000);
        if (!Array.isArray(result.text) || result.text[0]?.name_all !== name) {
            throw new Error('蓝奏云未确认同名 APK 已上传。请先检查目标目录，再决定是否补传。');
        }
        return target.href;
    }

    return { verifyFolder, upload };
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
    try {
        const uploader = createUploader({ cookie: process.env.LANZOU_COOKIE, folderId: process.env.LANZOU_FOLDER_ID });
        const arg = process.argv[2];
        if (arg === '--verify-folder') {
            await uploader.verifyFolder();
            console.log('蓝奏云目标目录验证通过：' + target.href);
        } else {
            const url = await uploader.upload(arg);
            console.log(`已上传 ${basename(arg)} 至 ${url}`);
        }
    } catch (error) {
        console.error('蓝奏云镜像失败：' + error.message);
        process.exitCode = 1;
    }
}
