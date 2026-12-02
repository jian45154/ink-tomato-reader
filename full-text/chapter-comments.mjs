// 章评（书圈讨论）来自 App 的 articleapi/feed，与段评接口不同。
// 返回结构仍保持 items / nextCursor，方便 Java 端统一分页。

function decodeEntities(value) {
  return value
    .replace(/&nbsp;/gi, ' ')
    .replace(/&lt;/gi, '<')
    .replace(/&gt;/gi, '>')
    .replace(/&quot;/gi, '"')
    .replace(/&#39;/gi, "'")
    .replace(/&amp;/gi, '&');
}

function htmlText(value) {
  return decodeEntities(value.replace(/<[^>]*>/g, ' '))
    .replace(/\s+/g, ' ')
    .trim();
}

function contentText(content) {
  if (typeof content === 'string') {
    if (!content.trim()) return '';
    try {
      return contentText(JSON.parse(content));
    } catch (invalid) {
      return htmlText(content);
    }
  }
  if (!content || typeof content !== 'object') return '';
  const skeleton = content.skeleton;
  if (skeleton && typeof skeleton.data === 'string') return htmlText(skeleton.data);
  if (typeof content.text === 'string') {
    if (content.text.trim().startsWith('{')) {
      try {
        const nested = contentText(JSON.parse(content.text));
        if (nested) return nested;
      } catch (invalid) {
        // Fall back to plain text below.
      }
    }
    return htmlText(content.text);
  }
  return '';
}

function authorOf(common) {
  const name = common?.user_info?.base_info?.user_name ?? common?.user_name;
  return typeof name === 'string' && name.trim() ? name.trim() : '书友';
}

/**
 * 解析 articleapi/feed 的一页。官方 feed 同时含章评(4)、帖子(3)和话题(6)。
 * cursor 是服务端 JSON 字符串，原样回传。
 */
export function chapterDiscussion(data, cursor) {
  if (!Array.isArray(data?.data_list)) throw new Error('Missing chapter discussion list');
  const items = [];
  const seen = new Set();
  for (const row of data.data_list) {
    const type = String(row?.data_type ?? '');
    if (type === '4' && row.comment && typeof row.comment === 'object') {
      const common = row.comment.common;
      const text = contentText(common?.content);
      if (!text) continue;
      const id = String(row.comment.comment_id ?? '');
      if (id && seen.has(`comment:${id}`)) continue;
      if (id) seen.add(`comment:${id}`);
      const stat = row.comment.stat ?? {};
      items.push({
        kind: '章评',
        author: authorOf(common),
        text,
        likes: Number(stat.digg_count) || 0,
        replies: Number(stat.reply_count) || 0
      });
      continue;
    }
    if (type !== '3' && type !== '6') continue;
    const entity = row.post ?? row.topic;
    if (!entity || typeof entity !== 'object') continue;
    const common = entity.common ?? {};
    const id = String((type === '6' ? entity.topic_id : entity.post_id) ?? '');
    const title = typeof common.title === 'string' ? common.title.trim() : '';
    const body = contentText(common.content);
    const text = [title, body].filter(Boolean).join('　');
    if (!text) continue;
    if (id && seen.has(`${type}:${id}`)) continue;
    if (id) seen.add(`${type}:${id}`);
    const stat = entity.stat ?? {};
    items.push({
      kind: type === '6' ? '话题' : '讨论',
      author: authorOf(common),
      text,
      likes: Number(stat.digg_count) || 0,
      replies: Number(type === '6' ? stat.comment_count : stat.reply_count) || 0
    });
  }
  const info = data.common_list_info ?? {};
  const more = info.has_more === true || info.has_more === 1 || info.has_more === '1';
  let nextCursor = more ? String(info.cursor ?? '') : '';
  if (nextCursor === String(cursor ?? '')) nextCursor = '';
  return {
    items,
    nextCursor,
    total: Number(info.total) || items.length
  };
}
