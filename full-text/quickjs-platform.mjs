// The engine has no DOM. Android owns HTTPS, deadlines and secure randomness.
if (typeof globalThis.URLSearchParams === 'undefined') {
  globalThis.URLSearchParams = class {
    constructor(properties) { this.properties = properties; }
    toString() {
      const encode = (value) => encodeURIComponent(String(value)).replace(/%20/g, '+')
        .replace(/[!'()~]/g, (c) => '%' + c.charCodeAt(0).toString(16).toUpperCase());
      return Object.entries(this.properties).map(([name, value]) => `${encode(name)}=${encode(value)}`).join('&');
    }
  };
}
if (typeof globalThis.AbortController === 'undefined') {
  globalThis.AbortController = class {
    signal = {};
    abort() { this.signal.aborted = true; }
  };
  globalThis.setTimeout = () => 0;
  globalThis.clearTimeout = () => {};
}
if (!globalThis.PaperSource) {
  const operations = ['random', 'uuid', 'hash', 'aes', 'zip', 'profile', 'saveProfile', 'done', 'request'];
  globalThis.PaperSource = Object.fromEntries(operations.map((name) => [
    name,
    (...args) => JSON.parse(globalThis.paperJava(name, JSON.stringify(args)))
  ]));
}
