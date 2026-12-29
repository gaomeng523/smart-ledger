const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const { isAskText } = require('../miniprogram/utils/ask-text');

test('日期、金额门槛和排行中的数字不会触发记账', () => {
  for (const text of [
    '12月吃饭花了多少？', '12月吃饭花了多少', '超过100元的支出有几笔？',
    '超过100元的支出有几笔', '2026年12月1日花了多少钱', '近7天有几次打车',
    '这个月花了500元吗', '有哪些超过99.9元的消费', '12月比11月多花了多少',
    '查一下最近3笔支出', '帮我列出前5笔消费', ' 12月的收入? ', '预算1000，还剩多少'
  ]) {
    assert.equal(isAskText(text), true, text);
  }
});

test('单笔、多笔、日期、数量和备注仍然走记账', () => {
  for (const text of [
    '', '   ', null, '午饭30元', '12月1日午饭30元', '早餐 12，打车 32，午饭 25',
    '买3瓶水6元', '房租 3200.50', '工资到账12000', '￥3100', '午饭30，还剩50',
    '电费120，比上月多花20', '12号打车32元', '买菜，30元', '外卖28元 饿了么'
  ]) {
    assert.equal(isAskText(text), false, String(text));
  }
});

for (const dataset of ['src/main/resources/ai/ask-eval.jsonl', 'tools/eval/ask-numeric.jsonl']) {
  test(`评测集 ${dataset} 中的问题全部进入问答`, () => {
    const file = path.join(__dirname, '../backend', dataset);
    const lines = fs.readFileSync(file, 'utf8').trim().split(/\r?\n/);
    for (const line of lines) {
      const { question } = JSON.parse(line);
      assert.equal(isAskText(question), true, question);
    }
  });
}
