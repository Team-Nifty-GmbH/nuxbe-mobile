function parse(address, base) {
    try {
        const url = new URL(address, base);

        return ['http:', 'https:'].includes(url.protocol) ? url : null;
    } catch {
        return null;
    }
}

// A plain page path of the server
function isPage(url) {
    try {
        return !url.pathname.startsWith('//') && !decodeURIComponent(url.pathname).includes('login-mobile');
    } catch {
        return false;
    }
}

/**
 * Finds the server a link or a notification refers to. A known one is opened under the address
 * it was set up with, matched by host because notifications leave out the port.
 *
 * @returns {{url: string, known: boolean}|null} null if there is nothing to open
 */
export function resolveServer(address, path, knownUrls) {
    const server = parse(address);

    if (!server || typeof path !== 'string' || !path.startsWith('/')) {
        return null;
    }

    const target = parse(path, server);
    if (target?.origin !== server.origin || !isPage(target)) {
        return null;
    }

    const serverUrl = server.origin + server.pathname.replace(/\/+$/, '');
    const match =
        knownUrls.find(url => url === serverUrl) ??
        knownUrls.find(url => parse(url)?.origin === server.origin) ??
        (server.port ? undefined : knownUrls.find(url => parse(url)?.hostname === server.hostname));

    return {
        url: match ?? serverUrl,
        known: match !== undefined
    };
}
