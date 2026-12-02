import assert from 'node:assert/strict';
import test from 'node:test';
import { chapterDiscussion } from './chapter-comments.mjs';

test('parses legacy chapter comments and discussion posts together', () => {
  const data = {
    data_list: [
      { data_type: 4, comment: {
        comment_id: 'c1',
        common: { content: { text: '章末评论' }, user_info: { base_info: { user_name: '读者甲' } } },
        stat: { digg_count: 3, reply_count: 1 }
      } },
      { data_type: 3, post: {
        post_id: 'p1',
        common: {
          title: '标题',
          content: { text: '{"skeleton":{"data":"<p>帖子 &amp; 正文</p>"}}' },
          user_info: { base_info: { user_name: '读者乙' } }
        },
        stat: { digg_count: 2, reply_count: 4 }
      } },
      { data_type: 4, comment: { common: { content: { text: '   ' } } } }
    ],
    common_list_info: { has_more: 1, cursor: 'next-page', total: 30 }
  };
  data.data_list.push(data.data_list[0], data.data_list[1]);
  assert.deepEqual(chapterDiscussion(data, ''), {
    items: [
      { kind: '章评', author: '读者甲', text: '章末评论', likes: 3, replies: 1 },
      { kind: '讨论', author: '读者乙', text: '标题　帖子 & 正文', likes: 2, replies: 4 }
    ],
    nextCursor: 'next-page',
    total: 30
  });
});

test('stops when the server repeats the current cursor', () => {
  assert.deepEqual(chapterDiscussion({
    data_list: [],
    common_list_info: { has_more: true, cursor: 'same' }
  }, 'same'), { items: [], nextCursor: '', total: 0 });
});
