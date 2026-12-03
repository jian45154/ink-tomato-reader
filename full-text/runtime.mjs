import './quickjs-platform.mjs';
import { FanqieClient } from 'openfanqie';
import { chapterParagraphs, commentCounts, commentPage, commentReplies } from './paragraphs.mjs';
import { chapterDiscussion } from './chapter-comments.mjs';
import { shouldRenewGuest } from './guest-recovery.mjs';

async function fetchFromAndroid(url, init) {
  const headers = { ...init.headers };
  if (url.includes('/novel/commentapi/comment/list/') || url.includes('/novel/articleapi/feed/')) {
    for (const name of Object.keys(headers)) if (name.toLowerCase() === 'x-ss-stub') delete headers[name];
  }
  const payload = init.body === undefined ? null : Buffer.from(init.body).toString('base64');
  const response = JSON.parse(await globalThis.PaperSource.request(
    url, init.method || 'GET', JSON.stringify(headers), payload));
  if (response.error) {
    const error = new Error(response.error);
    error.retryable = response.retryable === true;
    throw error;
  }
  return {
    status: response.status,
    ok: response.status >= 200 && response.status < 300,
    text: async () => response.text,
    arrayBuffer: async () => {
      const bytes = Buffer.from(response.text, 'utf8');
      return bytes.buffer.slice(bytes.byteOffset, bytes.byteOffset + bytes.byteLength);
    },
    headers: { getSetCookie: () => response.cookies }
  };
}

function createClient() {
  return new FanqieClient({ profilePath: 'guest', fetch: fetchFromAndroid, timeoutMs: 15000 });
}

let client = createClient();
let lastRenewal = 0;
let pending = Promise.resolve();

async function withGuest(operation) {
  try {
    return await operation(client);
  } catch (error) {
    // A previously persisted guest session can expire between app launches.
    if (!shouldRenewGuest(error, lastRenewal)) throw error;
    lastRenewal = Date.now();
    if (!globalThis.PaperSource.saveProfile('')) throw error;
    client = createClient();
    return operation(client);
  }
}

async function deliver(request, label, operation) {
  try {
    const data = await withGuest(operation);
    globalThis.PaperSource.done(request, JSON.stringify(data));
  } catch (error) {
    const status = Number(error.status);
    const message = error.message === 'Comments do not match the paragraph' ? '当前正文与番茄段评版本不匹配'
      : status === 429 ? label + '限流，请稍后再试'
      : status >= 400 ? label + '返回 HTTP ' + status
      : label + '暂不可用：' + error.message;
    globalThis.PaperSource.done(request, JSON.stringify({ error: message,
      rateLimited: status === 429,
      retryable: error.retryable === true || status === 408 || status >= 500 ||
        error.message?.startsWith('响应不是 JSON') === true }));
  }
}

function queue(request, label, operation) {
  pending = pending.catch(() => {}).then(() => deliver(request, label, operation));
  return pending;
}

globalThis.paperReadChapter = (request, bookId, chapterId) =>
  queue(request, '番茄完整正文', async (sdk) => {
    const chapter = await sdk.chapter(bookId, chapterId, { paragraphs: false });
    if (String(chapter.itemId) !== chapterId || !chapter.paragraphs.length || !chapter.title.trim()) {
      throw new Error('完整正文源没有返回当前章节文本');
    }
    const content = chapterParagraphs(chapter.paragraphs[0]);
    return {
      bookId,
      chapterId,
      title: chapter.title,
      ...content,
      complete: true
    };
  });

const forums = new Map();

globalThis.paperChapterComments = (request, bookId, chapterId, cursorValue) =>
  queue(request, '番茄章评', async (sdk) => {
    let forumId = forums.get(bookId);
    if (!forumId) {
      const forum = await sdk.get('/reading/ugc/forum/desc/v1/', [
        ['relative_id', bookId], ['relative_type', '1'],
        ['version_code', '74332'], ['version_name', '7.4.3.32'],
        ['update_version_code', '74332'], ['manifest_version_code', '74332'], ['pv_player', '74332']
      ]);
      forumId = String(forum?.forum?.forum_id ?? '');
      if (forumId === '0' || forum?.forum === null) return { items: [], nextCursor: '', total: 0 };
      if (!forumId) throw new Error('番茄未返回章评区信息');
      forums.set(bookId, forumId);
    }
    const cursor = String(cursorValue ?? '');
    const data = await sdk.post('/novel/articleapi/feed/v1/', [], {
      source: 2,
      channel: 7,
      aid: 1967,
      sort: 0,
      count: 20,
      cursor,
      business_param: {
        book_id: bookId,
        item_id: chapterId,
        forum_id: forumId,
        fold_type: 1,
        need_author_speak: true
      }
    });
    return chapterDiscussion(data, cursor);
  });

const commentQuery = [['compliance_status', '0']];
globalThis.paperCommentCounts = (request, chapterId) =>
  queue(request, '番茄段评统计', async (sdk) =>
    commentCounts(await sdk.get(`/novel/commentapi/idea/list/${chapterId}/v1/`, commentQuery)));

globalThis.paperCommentPage = (request, bookId, chapterId, anchorValue, itemVersion, cursor, expectedText) =>
  queue(request, '番茄段评列表', async (sdk) => {
    const anchor = Number(anchorValue);
    const result = await sdk.post(`/novel/commentapi/comment/list/${chapterId}/v1/`, commentQuery, {
      chapter_id: chapterId,
      comment_source: 2,
      comment_type: 1,
      group_type: 15,
      count: 12,
      sort: 1,
      cursor,
      business_param: { book_id: bookId, item_version: itemVersion, para_index: anchor }
    });
    return commentPage(result, anchor, cursor, expectedText);
  });

globalThis.paperCommentReplies = (request, bookId, chapterId, itemVersion, anchorValue, commentId, cursor) =>
  queue(request, '番茄楼中楼', async (sdk) => {
    const result = await sdk.post(`/novel/commentapi/reply/list/${commentId}/v1/`, [], {
      comment_source: 2,
      comment_type: 1,
      group_type: 15,
      count: 10,
      cursor,
      business_param: {
        need_count: true,
        book_id: bookId,
        chapter_id: chapterId,
        item_version: itemVersion,
        para_index: Number(anchorValue)
      }
    });
    return commentReplies(result, cursor);
  });
