/** 数字既可能是记账金额，也可能是查询日期、金额门槛或排行条数。 */
function isAskText(text) {
  const value = String(text || '').trim();
  if (!value) {
    return false;
  }

  // 明确的提问或查询指令优先，包括「12 月花了多少」「查一下最近 3 笔」。
  if (/[?？]$|多少|几笔|几号|几次|哪几|哪些|有没有|是否|吗$/.test(value)
      || /^(?:请)?(?:帮我)?(?:查一下|查查|查询|统计一下|列出|看看)/.test(value)) {
    return true;
  }

  // 有具体数字时「还剩 50」「比上月多花 20」也可能只是本次记账的备注。
  return !/\d/.test(value) && /比上个?月|还剩/.test(value);
}

module.exports = { isAskText };
