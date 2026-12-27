import assert from 'node:assert/strict';
import test from 'node:test';
import { resolveServer } from './server-link.js';

const known = ['https://erp.example.com', 'http://192.168.1.5:8080', 'https://example.org/erp'];

test('opens a known server under the address it was set up with', () => {
    assert.deepEqual(resolveServer('https://erp.example.com', '/orders/1', known), { url: known[0], known: true });
    assert.deepEqual(resolveServer('https://ERP.example.com/', '/', known), { url: known[0], known: true });
    assert.deepEqual(resolveServer('https://example.org', '/erp/orders', known), { url: known[2], known: true });
    // Notifications leave out the port
    assert.deepEqual(resolveServer('http://192.168.1.5', '/orders/1', known), { url: known[1], known: true });
    // Never downgraded to http
    assert.deepEqual(resolveServer('http://erp.example.com', '/', known), { url: known[0], known: true });
});

test('prefers the same port when a host runs several servers', () => {
    const servers = ['https://example.net:1000', 'https://example.net:2000'];

    assert.equal(resolveServer('https://example.net:2000', '/', servers).url, servers[1]);
});

test('tells servers in different folders of a host apart', () => {
    const servers = ['https://example.org/a', 'https://example.org/b'];

    assert.equal(resolveServer('https://example.org/b/', '/', servers).url, servers[1]);
});

test('reports every other server as unknown', () => {
    for (const [address, url] of [
        ['https://example.com', 'https://example.com'],
        ['http://192.168.1.5:9000', 'http://192.168.1.5:9000'],
        ['https://other.example', 'https://other.example'],
        ['https://other.example/base/?a=1#b', 'https://other.example/base'],
        ['https://erp.example.com.other.example', 'https://erp.example.com.other.example'],
        ['https://erp.example.com@other.example', 'https://other.example'],
        ['https://other.example\\@erp.example.com', 'https://other.example/@erp.example.com'],
    ]) {
        assert.deepEqual(resolveServer(address, '/', known), { url, known: false });
    }
    assert.equal(resolveServer('https://erp.example.com', '/', []).known, false);
});

test('ignores what is no server address or no path', () => {
    for (const address of ['javascript:alert(1)', 'file:///etc/hosts', 'erp.example.com', '', null]) {
        assert.equal(resolveServer(address, '/', known), null);
    }
    for (const path of ['.other.example/', '@other.example/', 'orders', '', null, undefined,
        '/login-mobile?redirect=/x', '/%6cogin-mobile', '/a/../login-mobile', '/login-\tmobile', '/%zz',
        '//other.example/', '/\\other.example/', '/\t/other.example/', '//other.example\\@erp.example.com/x',
        '/.//other.example/', '/a/..//other.example/', '/%2e//other.example/', '/.\\/other.example/']) {
        assert.equal(resolveServer('https://erp.example.com', path, known), null);
    }
});

test('opens pages that only mention the sign in', () => {
    assert.equal(resolveServer('https://erp.example.com', '/search?q=login-mobile', known).known, true);
});

test('survives a broken entry in the server history', () => {
    assert.equal(resolveServer('https://erp.example.com', '/', ['erp', null, known[0]]).known, true);
});
