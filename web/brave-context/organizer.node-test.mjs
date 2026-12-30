import assert from 'node:assert/strict';
import test from 'node:test';
import { adviceTabs, analyze, bookmarkMoves } from './organizer.mjs';

const tab = (id, fields) => ({
  id, url: 'https://github.com/trackmaster', windowId: 1, groupId: -1, ...fields,
});

test('groups by topic within each window and preserves pinned, private and grouped tabs', () => {
  const result = analyze([
    tab(1), tab(2), tab(3, { windowId: 2 }), tab(4, { groupId: 12 }),
    tab(5, { pinned: true }), tab(6, { incognito: true }),
    tab(7, { url: 'brave://extensions' }),
  ], []);
  assert.deepEqual(result.groups, [{ topic: 'Desarrollo', ids: [1, 2] }]);
  assert.equal(result.summary.tabs, 5);
  assert.equal(result.summary.duplicateTabs, 4);
  assert.equal(result.summary.grouped, 1);
  assert.equal(result.summary.groupable, 2);
});

test('leaves subfolders and managed items in place while sorting editable links', () => {
  const publicLink = (id, title) => ({ id, title, url: 'https://example.org/' + id });
  const tree = [{ id: 'root', children: [
    publicLink('z', 'Zeta'),
    { id: 'fixed', children: [], unmodifiable: 'managed' },
    publicLink('a', 'Alfa'),
    { id: 'subfolder', children: [] },
    publicLink('b', 'Beta'),
  ] }];
  const [result] = bookmarkMoves(tree);
  assert.deepEqual(result.order, ['a', 'fixed', 'b', 'subfolder', 'z']);
  assert.deepEqual(bookmarkMoves([{ ...tree[0], unmodifiable: 'managed' }]), []);
});

test('suggests inactive tabs using last access and excludes the active tab', () => {
  const day = 86400000;
  const result = analyze([tab(1, { lastAccessed: day }), tab(2, { lastAccessed: day, active: true })], [], 10 * day);
  assert.equal(result.summary.inactive, 1);
});

test('prepares recent tabs for Gemini using the title and URL path', () => {
  const candidates = adviceTabs([
    tab(1, { title: 'Repositorio', lastAccessed: 5 }),
    tab(2, { title: 'Curso', url: 'https://user:pass@example.org/curso?token=private#session', lastAccessed: 7 }),
    tab(3, { title: 'Privada', incognito: true }),
    tab(4, { title: 'Configuración', url: 'brave://extensions' }),
    tab(5, { title: 'TrackMaster', url: 'http://localhost:5173/', lastAccessed: 8 }),
  ], new Set(['http://localhost:5173']));
  assert.deepEqual(candidates, [
    { title: 'Curso', url: 'https://example.org/curso' },
    { title: 'Repositorio', url: 'https://github.com/trackmaster' },
  ]);
});
