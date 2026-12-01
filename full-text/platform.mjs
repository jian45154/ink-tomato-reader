export function randomBytes(size) {
  return Buffer.from(globalThis.PaperSource.random(size), 'base64');
}

export function randomUUID() {
  return globalThis.PaperSource.uuid();
}

export function createHash(algorithm) {
  const parts = [];
  return {
    update(part) {
      parts.push(Buffer.from(part));
      return this;
    },
    digest(encoding) {
      const encoded = globalThis.PaperSource.hash(algorithm, Buffer.concat(parts).toString('base64'));
      if (!encoded) throw new Error('摘要失败');
      const result = Buffer.from(encoded, 'base64');
      return encoding ? result.toString(encoding) : result;
    }
  };
}

function cipher(algorithm, key, iv, decrypt) {
  const parts = [];
  let padding = true;
  return {
    setAutoPadding(value) { padding = value; },
    update(part) {
      parts.push(Buffer.from(part));
      return Buffer.alloc(0);
    },
    final() {
      const encoded = globalThis.PaperSource.aes(algorithm, Buffer.from(key).toString('base64'),
        Buffer.from(iv).toString('base64'), Buffer.concat(parts).toString('base64'), decrypt, padding);
      if (encoded === null) throw new Error('正文解码失败');
      return Buffer.from(encoded, 'base64');
    }
  };
}

export function createCipheriv(algorithm, key, iv) {
  return cipher(algorithm, key, iv, false);
}

export function createDecipheriv(algorithm, key, iv) {
  return cipher(algorithm, key, iv, true);
}

function zip(bytes, decompress) {
  const encoded = globalThis.PaperSource.zip(Buffer.from(bytes).toString('base64'), decompress);
  if (encoded === null) throw new Error('正文压缩格式无效');
  return Buffer.from(encoded, 'base64');
}

export function gzipSync(bytes) { return zip(bytes, false); }
export function gunzipSync(bytes) { return zip(bytes, true); }

// The SDK manages one profile; paths never cross into the Android filesystem.
export async function readFile() {
  const profile = globalThis.PaperSource.profile();
  if (!profile) throw Object.assign(new Error('Profile not present'), { code: 'ENOENT' });
  return profile;
}

export async function writeFile(path, data) {
  if (!globalThis.PaperSource.saveProfile(data)) throw new Error('保存正文源会话失败');
}

export async function mkdir() {}
export function dirname() { return '.'; }
