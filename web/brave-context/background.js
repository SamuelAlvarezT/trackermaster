import { adviceTabs, analyze, bookmarkMoves } from './organizer.mjs';

const alarm = 'trackmaster-daily-context';
const acceptedOrigins = new Set(['http://localhost:5173', 'http://127.0.0.1:5173']);
let queue = Promise.resolve();
const serial = work => {
  const result = queue.then(work);
  queue = result.catch(console.warn);
  return result;
};
const day = (at = Date.now()) => new Date(at).toLocaleDateString('sv-SE');

async function refresh() {
  const [tabs, bookmarks, { history = {} }] = await Promise.all([
    chrome.tabs.query({}), chrome.bookmarks.getTree(), chrome.storage.local.get('history'),
  ]);
  const { summary } = analyze(tabs, bookmarks);
  history[day(summary.at)] = summary;
  const recent = Object.fromEntries(Object.entries(history).sort(([a], [b]) => b.localeCompare(a)).slice(0, 32));
  await chrome.storage.local.set({ history: recent });
}

async function schedule() {
  if (!await chrome.alarms.get(alarm)) await chrome.alarms.create(alarm, { periodInMinutes: 60 });
  const { history = {} } = await chrome.storage.local.get('history');
  if (!history[day()]) await refresh();
}

chrome.runtime.onInstalled.addListener(() => void serial(schedule));
chrome.runtime.onStartup.addListener(() => void serial(schedule));
chrome.alarms.onAlarm.addListener(event => { if (event.name === alarm) void serial(schedule); });

async function organize(tabs) {
  const { groups } = analyze(tabs, []);
  for (const group of groups) {
    const tabs = await Promise.all(group.ids.map(id => chrome.tabs.get(id).catch(() => null)));
    const fresh = analyze(tabs.filter(Boolean), []).groups.find(item => item.topic === group.topic);
    if (!fresh) continue;
    const groupId = await chrome.tabs.group({ tabIds: fresh.ids });
    await chrome.tabGroups.update(groupId, { title: group.topic });
  }
}

async function sortBookmarks() {
  for (const folder of bookmarkMoves(await chrome.bookmarks.getTree())) {
    const current = (await chrome.bookmarks.getChildren(folder.id)).map(child => child.id);
    if (current.length !== folder.before.length || current.some((id, index) => id !== folder.before[index])) continue;
    for (const [index, id] of folder.order.entries()) {
      if (current[index] === id) continue;
      const existing = current.indexOf(id);
      if (folder.linkIds.has(id)) {
        await chrome.bookmarks.move(id, { parentId: folder.id, index });
        current.splice(existing, 1);
        current.splice(index, 0, id);
      } else {
        // Move intervening links to the end until the fixed item reaches its slot.
        while (current[index] !== id && folder.linkIds.has(current[index])) {
          await chrome.bookmarks.move(current[index], { parentId: folder.id });
          current.push(current.splice(index, 1)[0]);
        }
      }
    }
  }
}

chrome.runtime.onMessage.addListener((message, sender, respond) => {
  if (!sender.tab || sender.frameId !== 0 || !acceptedOrigins.has(sender.origin) ||
      !['status', 'analyze', 'group', 'sort', 'organize', 'advice-tabs'].includes(message?.command)) return;
  void serial(async () => {
    try {
      let tabs;
      if (message.command === 'advice-tabs' || message.command === 'organize' || message.command === 'group') tabs = await chrome.tabs.query({});
      if (message.command === 'advice-tabs') {
        respond({ tabs: adviceTabs(tabs, acceptedOrigins).slice(0, 8) });
        return;
      }
      if (message.command === 'group' || message.command === 'organize') await organize(tabs);
      if (message.command === 'sort' || message.command === 'organize') await sortBookmarks();
      if (message.command !== 'status') await refresh();
      else await schedule();
      const { history = {} } = await chrome.storage.local.get('history');
      respond({ history: Object.values(history),
        ...(message.command === 'organize' ? { tabs: adviceTabs(tabs, acceptedOrigins).slice(0, 8) } : {}) });
    } catch {
      respond({ error: 'Brave no pudo completar la operación. Actualiza el análisis para revisar el estado actual.' });
    }
  });
  return true;
});
