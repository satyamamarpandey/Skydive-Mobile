// A tiny promise wrapper over one IndexedDB database (P2-12). Every function rejects cleanly
// when IndexedDB is unavailable (private mode, blocked, disabled).

const DB_VERSION = 2; // 2 (P3): the 'guides' store
const STORES = ['vault', 'guides'];

/** openKv(dbName, store) -> { get, put, delete, keys }. */
export function openKv(dbName = 'updraft', store = 'vault', idb = globalThis.indexedDB) {
  let dbp = null;
  const open = () => {
    if (dbp) return dbp;
    dbp = new Promise((resolve, reject) => {
      if (!idb) { reject(new Error('IndexedDB is not available')); return; }
      let req;
      try { req = idb.open(dbName, DB_VERSION); } catch (e) { reject(e); return; }
      req.onupgradeneeded = () => {
        const db = req.result;
        for (const s of STORES) if (!db.objectStoreNames.contains(s)) db.createObjectStore(s);
      };
      req.onsuccess = () => {
        const db = req.result;
        // A deleteDatabase (or a newer version) elsewhere must not be blocked by this connection.
        db.onversionchange = () => { db.close(); dbp = null; };
        db.onclose = () => { dbp = null; };
        resolve(db);
      };
      req.onerror = () => reject(req.error || new Error('IndexedDB error'));
      req.onblocked = () => reject(new Error('IndexedDB is blocked'));
    });
    dbp.catch(() => { dbp = null; });
    return dbp;
  };
  const run = async (mode, fn) => {
    const db = await open();
    return new Promise((resolve, reject) => {
      let tx;
      try { tx = db.transaction(store, mode); } catch (e) { dbp = null; reject(e); return; }
      const r = fn(tx.objectStore(store));
      tx.oncomplete = () => resolve(r && 'result' in r ? r.result : undefined);
      tx.onerror = () => reject(tx.error || new Error('IndexedDB error'));
      tx.onabort = () => reject(tx.error || new Error('IndexedDB aborted'));
    });
  };
  return {
    get: (k) => run('readonly', (s) => s.get(k)),
    put: (k, v) => run('readwrite', (s) => s.put(v, k)),
    delete: (k) => run('readwrite', (s) => s.delete(k)),
    keys: () => run('readonly', (s) => s.getAllKeys()),
  };
}
