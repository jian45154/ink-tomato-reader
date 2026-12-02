export function shouldRenewGuest(error, lastRenewal, now = Date.now()) {
  if (now - lastRenewal < 60_000 || error?.status !== 200) return false;
  if (![110, -1].includes(Number(error.code))) {
    return error.path === '/reading/reader/full/v' && /^响应不是\s*JSON\b/.test(error.message ?? '');
  }
  return error.path === '/reading/reader/full/v'
    || error.path?.startsWith('/novel/commentapi/')
    || error.path?.startsWith('/novel/articleapi/')
    || error.path?.startsWith('/reading/ugc/');
}
