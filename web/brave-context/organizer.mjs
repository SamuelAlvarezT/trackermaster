const topics = [
  ['Aprendizaje', /\b(curso|cursos|course|courses|coursera|udemy|edx|classroom|tutorial)\b/i],
  ['Desarrollo', /\b(github|gitlab|stackoverflow|developer|devdocs|localhost)\b/i],
  ['Investigación e IA', /\b(arxiv|scholar|chatgpt|huggingface|gemini|perplexity)\b/i],
  ['Documentos', /\b(pdf|notion|office|docs\.google|drive\.google)\b/i],
];

function webUrl(value) {
  try {
    const url = new URL(value);
    return ['http:', 'https:'].includes(url.protocol) ? url : null;
  } catch { return null; }
}

function duplicates(values) {
  return values.length - new Set(values).size;
}

export function adviceTabs(tabs, excludedOrigins = new Set()) {
  const candidates = new Map();
  const recent = [...tabs].sort((first, second) => (second.lastAccessed ?? 0) - (first.lastAccessed ?? 0));
  for (const tab of recent) {
    const url = !tab.incognito && webUrl(tab.url);
    if (!url || excludedOrigins.has(url.origin)) continue;
    const address = url.origin + url.pathname;
    const item = { url: address.length <= 500 ? address : url.origin, title: (tab.title ?? '').trim().slice(0, 180) };
    const key = JSON.stringify(item);
    if (!candidates.has(key)) candidates.set(key, item);
  }
  return [...candidates.values()];
}

export function bookmarkMoves(roots) {
  const folders = [];
  const collator = new Intl.Collator('es', { sensitivity: 'base', numeric: true });
  function visit(folder) {
    if (folder.unmodifiable) return;
    const children = folder.children ?? [];
    const links = children.filter(child => child.url && !child.unmodifiable);
    // Keep folders and managed items in their existing slots.
    const sorted = [...links].sort((a, b) => collator.compare(a.title, b.title));
    const linkIds = new Set(links.map(link => link.id));
    let next = 0;
    const order = children.map(child => linkIds.has(child.id) ? sorted[next++].id : child.id);
    if (order.some((id, index) => id !== children[index].id)) {
      folders.push({ id: folder.id, before: children.map(child => child.id), order, linkIds });
    }
    children.filter(child => child.children).forEach(visit);
  }
  roots.forEach(visit);
  return folders;
}

export function analyze(tabs, bookmarks, now = Date.now()) {
  const pages = tabs.filter(tab => !tab.incognito && webUrl(tab.url));
  const buckets = new Map();
  const openTopics = new Map();
  let inactive = 0;
  for (const tab of pages) {
    const url = webUrl(tab.url);
    const topic = topics.find(([, pattern]) => pattern.test(url.hostname + ' ' + url.pathname))?.[0];
    if (tab.lastAccessed && !tab.active && now - tab.lastAccessed >= 7 * 86400000) inactive++;
    if (!topic) continue;
    openTopics.set(topic, (openTopics.get(topic) ?? 0) + 1);
    if (tab.pinned || tab.groupId !== -1 || tab.id == null) continue;
    const key = JSON.stringify([tab.windowId, topic]);
    const bucket = buckets.get(key) ?? { topic, ids: [] };
    bucket.ids.push(tab.id);
    buckets.set(key, bucket);
  }
  const groups = [...buckets.values()].filter(bucket => bucket.ids.length > 1);
  const bookmarkUrls = [];
  function count(node) {
    if (node.url) bookmarkUrls.push(node.url);
    node.children?.forEach(count);
  }
  bookmarks.forEach(count);
  return {
    groups,
    summary: {
      at: now, tabs: pages.length, grouped: new Set(pages.filter(tab => tab.groupId >= 0).map(tab => tab.groupId)).size,
      duplicateTabs: duplicates(pages.map(tab => tab.url)), inactive,
      groupable: groups.reduce((total, group) => total + group.ids.length, 0),
      projects: [...openTopics].map(([name, count]) => ({ name, count })),
      bookmarks: bookmarkUrls.length, duplicateBookmarks: duplicates(bookmarkUrls),
      sortableFolders: bookmarkMoves(bookmarks).length,
    },
  };
}
