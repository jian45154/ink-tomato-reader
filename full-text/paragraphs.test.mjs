import assert from 'node:assert/strict';
import test from 'node:test';
import { chapterParagraphs, commentCounts, commentPage, commentReplies } from './paragraphs.mjs';

test('anchors come from the actual blocks, not rendered paragraph indices', () => {
  const chapter = chapterParagraphs(`
    <p p_idx="40000"><blk p_idx="17">正文 &amp; 段落</blk></p>
    <p><blk p_idx="18"><img src="picture"></blk></p>
    <p><blk p_idx="19">不同</blk><blk p_idx="20">区段</blk></p>
    <p><blk p_idx="21">结尾</blk></p>
  `);
  assert.deepEqual(chapter, {
    paragraphs: ['正文 & 段落', '不同区段', '结尾'],
    paragraphIds: [17, null, 21]
  });
});

test('empty upstream chapter version uses version 0 in comment requests', () => {
  assert.deepEqual(commentCounts({ item_version: '', data: { 17: { count: 12 }, 18: { count: 0 } } }),
    { itemVersion: '0', groups: [{ upstreamIndex: 17, count: 12 }] });
  assert.deepEqual(commentCounts({ data: {} }), { itemVersion: '0', groups: [] });
});

test('filters off-paragraph comments and stops on a repeated cursor', () => {
  function row(index, quote) {
    return { comment: {
      comment_id: '12345',
      stat: { reply_count: 3 },
      common: { content: { text: '一条评论' }, user_info: { base_info: { user_name: '读者甲' } } },
      expand: { comment_pos: { start_para_index: index }, para_src_content: quote }
    } };
  }
  const response = {
    data_list: [row(17, '正文'), row(18, '正文'), row(17, '修订前的正文')],
    common_list_info: { has_more: true, cursor: '12' }
  };
  assert.deepEqual(commentPage(response, 17, '12', '正文'), {
    items: [{ author: '读者甲', text: '一条评论', commentId: '12345', replies: 3 }],
    nextCursor: ''
  });
  assert.throws(() => commentPage(response, 18, '', '不相干的文本'), /do not match/);
});

test('parses paginated second-level paragraph replies', () => {
  assert.deepEqual(commentReplies({
    reply_list: [{ Common: { content: { text: '回复正文' }, user_info: { base_info: { user_name: '读者乙' } } } }],
    comment_list_info: { total: 7, has_more: true, cursor: 'next' }
  }, ''), {
    items: [{ author: '读者乙', text: '回复正文', replies: 0 }],
    total: 7,
    nextCursor: 'next'
  });
});

test('a matching page with unsupported items can still have a next cursor', () => {
  const response = {
    data_list: [{ expand: { comment_pos: { start_para_index: 17 }, para_src_content: '同一段　文字' } }],
    common_list_info: { has_more: '1', cursor: 'next' }
  };
  assert.deepEqual(commentPage(response, 17, '', '同一段 文字'), { items: [], nextCursor: 'next' });
  response.common_list_info.has_more = '0';
  assert.deepEqual(commentPage(response, 17, '', '同一段 文字'), { items: [], nextCursor: '' });
});
