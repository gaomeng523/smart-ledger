/**
 * 环境与地址配置（§7.3）
 * 约定：域名只在此处声明，禁止散落到各页面。
 *
 * 本地联调提醒：微信开发者工具需关闭「校验合法域名」才能请求本机地址
 * （project.config.json 已设 urlCheck:false）。
 * 注意：dev 用 127.0.0.1 而非 localhost —— 开发者工具下 localhost 可能被解析为 IPv6/走代理导致请求挂起。
 */

// 微信正式版和体验版走线上，开发工具及未知环境默认只访问本机。
const account = typeof wx !== 'undefined' && typeof wx.getAccountInfoSync === 'function'
  ? wx.getAccountInfoSync() : null;
const appInfo = (account && account.miniProgram) || {};
const ENV = ['release', 'trial'].includes(appInfo.envVersion) ? 'prod' : 'dev';
// 微信仅在正式版提供可靠的线上版本号，体验与开发共用候选版本。
const VERSION = (appInfo.envVersion === 'release' && appInfo.version) || '1.2.1';

const BASE_URL_MAP = {
  // 真机联调时替换为电脑的局域网地址，提交前恢复为回环地址
  dev: 'http://127.0.0.1:8080',
  // 正式环境：已备案域名 + HTTPS（Nginx 443 反代到本机 8080）
  prod: 'https://api.gmenggmeng.cn'
};

module.exports = {
  ENV,
  VERSION,
  BASE_URL: BASE_URL_MAP[ENV]
};
