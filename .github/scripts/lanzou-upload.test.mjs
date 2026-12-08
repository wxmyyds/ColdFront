import assert from 'node:assert/strict';
import { mkdtemp, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { test } from 'node:test';
import { createUploader } from './lanzou-upload.mjs';

const cookie = 'session=synthetic-test-value';
const folderId = '12345';
const fileName = 'ColdFront-v1.0.2-rc.1.apk';
const fixture = Buffer.from([0x50, 0x4b, 0x00, 0xff]);
const folder = { zt: 1, info: { new_url: 'https://other.lanzoue.com/b00ybgc8mf' } };

async function apkFixture(t) {
    const dir = await mkdtemp(join(tmpdir(), 'coldfront-upload-'));
    t.after(() => rm(dir, { recursive: true, force: true }));
    const path = join(dir, fileName);
    await writeFile(path, fixture);
    return path;
}

test('uploads the same APK bytes and name to the verified folder', async t => {
    const calls = [];
    const uploader = createUploader({ cookie, folderId, send: async (url, request) => {
        calls.push(url);
        assert.equal(request.method, 'POST');
        assert.equal(request.redirect, 'manual');
        assert.equal(request.headers.Cookie, cookie);
        if (url.endsWith('/doupload.php')) {
            assert.equal(request.body.get('task'), '18');
            assert.equal(request.body.get('folder_id'), folderId);
            return Response.json(folder);
        }
        assert.equal(request.body.get('folder_id_bb_n'), folderId);
        assert.equal(request.body.get('name'), fileName);
        const file = request.body.get('upload_file');
        assert.equal(file.name, fileName);
        assert.deepEqual(Buffer.from(await file.arrayBuffer()), fixture);
        return Response.json({ zt: 1, text: [{ name_all: fileName }] });
    } });
    assert.equal(await uploader.upload(await apkFixture(t)), 'https://wwamg.lanzoue.com/b00ybgc8mf');
    assert.deepEqual(calls, ['https://pc.woozooo.com/doupload.php', 'https://pc.woozooo.com/html5up.php']);
});

test('rejects missing credentials and rejects root or share codes as folder IDs', () => {
    assert.throws(() => createUploader({ folderId }), /LANZOU_COOKIE/);
    assert.throws(() => createUploader({ cookie: 'Cookie: ' + cookie, folderId }), /LANZOU_COOKIE/);
    for (const id of [undefined, '-1', 'b00ybgc8mf']) {
        assert.throws(() => createUploader({ cookie, folderId: id }), /LANZOU_FOLDER_ID/);
    }
});

test('does not upload when folder verification fails', async t => {
    const apk = await apkFixture(t);
    for (const [response, error] of [
        [Response.json({ zt: 1, info: { new_url: 'https://wwamg.lanzoue.com/b00wrong' } }), /目录 ID/],
        [Response.json({ zt: 9, info: cookie }), /登录会话已过期/],
        [new Response(null, { status: 302, headers: { Location: 'https://example.test/' } }), /HTTP 302/],
        [new Response('<html>login</html>'), /未收到有效响应/],
    ]) {
        let count = 0;
        const uploader = createUploader({ cookie, folderId, send: async () => { count++; return response; } });
        await assert.rejects(uploader.upload(apk), failure => {
            assert.match(failure.message, error);
            assert.ok(!failure.message.includes(cookie));
            return true;
        });
        assert.equal(count, 1);
    }
});

test('does not claim success if the server does not confirm the requested filename', async t => {
    const uploader = createUploader({ cookie, folderId, send: async url => Response.json(
        url.endsWith('/doupload.php') ? folder : { zt: '1', text: [{ name_all: 'other.apk' }] },
    ) });
    await assert.rejects(uploader.upload(await apkFixture(t)), /未确认同名 APK/);
});
