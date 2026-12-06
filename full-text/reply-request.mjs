export function paragraphReplyRequest(commentId, cursor = '') {
  const id = String(commentId ?? '');
  if (!/^\d{1,32}$/.test(id)) throw new Error('Invalid paragraph comment ID');
  return {
    path: `/novel/commentapi/reply/list/${id}/v1/`,
    query: [['compliance_status', '0']],
    body: {
      comment_source: 5,
      comment_type: 1,
      group_type: 15,
      count: 10,
      cursor: String(cursor ?? '')
    }
  };
}
