#!/usr/bin/env node
// Список приложений из категории «智能手表» (WATCH 3 series) телефонного AppGallery.
//
// Это единственный каталог часов, доступный без устройства: он содержит легаси
// приложения Watch 3/4 (HarmonyOS 3/4). Приложения HarmonyOS 5+ (например,
// HA Dial) в нём отсутствуют — они отдаются только wear-магазину на часах.
//
// Использование:
//   node scripts/appgallery-watch-category.mjs [ru|eu|cn] [--json]
//
// Требуется Node.js 18+ (глобальный fetch).

const UA = 'HiSpace##16.5.1.301##google##Pixel 8 Pro';

const ZONES = {
  cn: { host: 'store-drcn.hispace.dbankcloud.com', locale: 'zh_CN' },
  ru: { host: 'store-drru.hispace.dbankcloud.ru', locale: 'ru_RU' },
  eu: { host: 'store-dre.hispace.dbankcloud.com', locale: 'en_GB' },
};

const CATEGORIES_TAB = '3f8d5e0c095b40cb93c9809b8554856d';
const WATCH_TAB_NAME = '智能手表';

async function call(host, params) {
  const res = await fetch(`https://${host}/hwmarket/api/clientApi`, {
    method: 'POST',
    headers: { 'User-Agent': UA, 'Content-Type': 'application/x-www-form-urlencoded' },
    body: new URLSearchParams(params).toString(),
  });
  if (!res.ok) throw new Error(`HTTP ${res.status}`);
  return res.json();
}

async function session(host, locale) {
  const deviceId = Array.from(crypto.getRandomValues(new Uint8Array(32)))
    .map((b) => b.toString(16).padStart(2, '0'))
    .join('');
  const base = {
    ver: '1.1',
    locale,
    serviceType: '0',
    ts: String(Date.now()),
    net: '1',
    brand: 'HUAWEI',
    manufacturer: 'HUAWEI',
    subBrand: '0',
    deviceId,
    deviceIdType: '9',
  };
  const front = await call(host, {
    ...base,
    method: 'client.front2',
    version: '16.5.1',
    versionCode: '160501301',
    packageName: 'com.huawei.appmarket',
    zone: '1',
    phoneType: 'Pixel 8 Pro',
    firmwareVersion: '16',
    isFirstLaunch: '1',
    oobe: '0',
    needServiceZone: '1',
  });
  if (!front.sign) throw new Error(`front2: ${front.rtnCode} ${front.rtnDesc ?? ''}`);
  return { base, sign: front.sign, zone: front.serviceZone, tabs: front.tabInfo ?? [] };
}

function findTab(tabs, id) {
  for (const tab of tabs ?? []) {
    if ((tab.realTabId || tab.tabId || '').startsWith(id)) return tab;
    const child = findTab(tab.tabInfo, id);
    if (child) return child;
  }
  return null;
}

async function tabPage(host, sess, uri, page = 1) {
  return call(host, {
    ...sess.base,
    ts: String(Date.now()),
    method: 'client.getTabDetail',
    sign: sess.sign,
    uri,
    reqPageNum: String(page),
    maxResults: '100',
    isSupportPage: '1',
  });
}

function collect(node, apps, more) {
  if (Array.isArray(node)) {
    for (const item of node) collect(item, apps, more);
    return;
  }
  if (!node || typeof node !== 'object') return;
  if (node.package && node.name && node.appid) {
    apps.set(node.package, {
      name: node.name,
      package: node.package,
      appId: node.appid,
      version: node.appVersionName,
      ctype: node.ctype,
      hardwareType: node.hardwareType,
      price: node.price,
    });
  }
  if (node.detailId && String(node.detailId).startsWith('automore|')) more.add(node.detailId);
  collect(node.list, apps, more);
  collect(node.dataList, apps, more);
  collect(node.tabInfo, apps, more);
}

async function listWatchApps(zoneKey) {
  const zone = ZONES[zoneKey];
  if (!zone) throw new Error(`unknown zone ${zoneKey}; use cn, ru or eu`);
  const { host, locale } = zone;

  const sess = await session(host, locale);
  const categories = findTab(sess.tabs, CATEGORIES_TAB);
  if (!categories) throw new Error('categories tab not found');

  const categoriesPage = await tabPage(host, sess, categories.tabId);
  const watchTab = (categoriesPage.tabInfo ?? []).find((t) => t.tabName === WATCH_TAB_NAME);
  if (!watchTab) throw new Error(`category ${WATCH_TAB_NAME} not found`);

  const apps = new Map();
  const more = new Set();
  for (let page = 1; page <= 5; page += 1) {
    const res = await tabPage(host, sess, watchTab.tabId, page);
    collect(res.layoutData, apps, more);
    if (!res.hasNextPage) break;
  }
  let sections = 0;
  for (const uri of more) {
    if (sections >= 8) break;
    sections += 1;
    collect((await tabPage(host, sess, uri)).layoutData, apps, more);
  }

  return { zone: sess.zone, host, count: apps.size, apps: [...apps.values()] };
}

const args = process.argv.slice(2);
const zoneKey = args.find((a) => !a.startsWith('-')) ?? 'ru';
const json = args.includes('--json');

try {
  const result = await listWatchApps(zoneKey);
  if (json) {
    console.log(JSON.stringify(result, null, 2));
  } else {
    console.log(`zone: ${result.zone} (${result.host}) — ${result.count} apps`);
    for (const app of result.apps) {
      console.log(`${app.appId}\t${app.package}\t${app.version ?? '?'}\t${app.name}`);
    }
  }
} catch (error) {
  console.error('error:', error.message);
  process.exit(1);
}
