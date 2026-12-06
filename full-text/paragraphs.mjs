import { markupToText } from './node_modules/openfanqie/src/crypt/book.js';

// The visible paragraph and its server anchor must come from the same block.
export function chapterParagraphs(markup) {
  const paragraphs = [];
  const paragraphIds = [];
  for (const match of markup.matchAll(/<p\b[^>]*>([\s\S]*?)<\/p>/gi)) {
    const lines = markupToText(match[0]);
    const ids = [...match[1].matchAll(/<blk\b[^>]*\bp_idx\s*=\s*["'](\d+)["']/gi)]
      .map((block) => Number(block[1]));
    const id = ids.length > 0 && Number.isSafeInteger(ids[0]) && ids[0] <= 2147483647
      && ids.every((value) => value === ids[0]) ? ids[0] : null;
    for (const line of lines) {
      paragraphs.push(line);
      paragraphIds.push(lines.length === 1 ? id : null);
    }
  }
  if (paragraphs.length === 0) {
    for (const line of markupToText(markup)) {
      paragraphs.push(line);
      paragraphIds.push(null);
    }
  }
  return { paragraphs, paragraphIds };
}

export function commentCounts(data) {
  if (!data?.data || typeof data.data !== 'object') {
    throw new Error('Missing paragraph statistics');
  }
  const groups = [];
  for (const [key, record] of Object.entries(data.data)) {
    const index = Number(key), count = Number(record?.count);
    if (/^\d+$/.test(key) && Number.isInteger(index) && index <= 2147483647
        && Number.isInteger(count) && count > 0 && count <= 2147483647) {
      groups.push({ upstreamIndex: index, count });
    }
  }
  return { itemVersion: String(data.item_version ?? '').trim() || '0', groups };
}

export function commentPage(data, anchor, cursor, expectedText) {
  if (!Array.isArray(data?.data_list)) throw new Error('Missing paragraph comment list');
  const items = [];
  const normalize = (text) => text.replace(/\s+/gu, ' ').trim();
  const expected = normalize(expectedText);
  let matched = false;
  for (const row of data.data_list) {
    const comment = row?.comment ?? row;
    const sourceText = comment?.expand?.para_src_content;
    if (comment?.expand?.comment_pos?.start_para_index == null
        || typeof sourceText === 'string' && sourceText.trim() && normalize(sourceText) !== expected
        || Number(comment.expand.comment_pos.start_para_index) !== anchor) {
      continue;
    }
    matched = true;
    const common = comment.common;
    const content = common?.content;
    const text = content?.text ?? common?.text;
    const author = common?.user_info?.base_info?.user_name ?? common?.user_name;
    const image = content?.image_data_list?.image_data;
    if (typeof text === 'string' && text.trim() || Array.isArray(image) && image.length > 0) {
      items.push({ author: typeof author === 'string' && author.trim() ? author : '读者',
        text: typeof text === 'string' && text.trim() ? text : '［图片］',
        commentId: String(comment.comment_id ?? comment.id ?? ''),
        replies: Number(comment.stat?.reply_count ?? comment.reply_count ?? comment.replyCount) || 0 });
    }
  }
  if (data.data_list.length > 0 && !matched) throw new Error('Comments do not match the paragraph');
  const metadata = data.common_list_info;
  const nextCursor = [true, 1, '1'].includes(metadata?.has_more) ? String(metadata.cursor ?? '') : '';
  return { items, nextCursor: nextCursor === cursor ? '' : nextCursor };
}

export function commentReplies(data, cursor) {
  const payload = data?.reply_list || data?.data_list ? data : data?.data ?? data;
  const list = payload?.reply_list ?? payload?.data_list;
  if (!Array.isArray(list)) throw new Error('Missing paragraph reply list');
  const items = [];
  for (const row of list) {
    const reply = row?.reply ?? row;
    const common = reply?.Common ?? reply?.common ?? reply?.comment?.common ?? {};
    const content = common.content ?? {};
    const text = content.text ?? common.text ?? reply?.content?.text ?? reply?.text;
    const user = common.user_info?.base_info ?? common.user_info ?? {};
    if (typeof text === 'string' && text.trim()) {
      items.push({
        author: String(user.user_name ?? common.user_name ?? reply?.user_name ?? '读者'),
        text: text.trim(),
        replies: 0
      });
    }
  }
  const info = payload.comment_list_info ?? payload.common_list_info ?? {};
  const more = info.has_more === true || info.has_more === 1 || info.has_more === '1';
  const nextCursor = more ? String(info.cursor ?? '') : '';
  const total = Number(info.total ?? info.total_count ?? payload.total) || items.length;
  if (list.length === 0 && total > 0) {
    throw new Error(`Paragraph reply list is empty (total=${total})`);
  }
  return {
    items,
    total,
    nextCursor: nextCursor === String(cursor ?? '') ? '' : nextCursor
  };
}
