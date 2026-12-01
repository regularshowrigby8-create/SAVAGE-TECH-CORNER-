import json
import os
import sqlite3
import time
from pathlib import Path


class Store:
    def __init__(self, filename=None):
        filename = filename or os.getenv('ZEXXPLAY_DB', '.data/zexxplay.sqlite3')
        if filename != ':memory:':
            Path(filename).parent.mkdir(parents=True, exist_ok=True)
        self.db = sqlite3.connect(filename)
        self.db.execute('PRAGMA journal_mode=WAL')
        self.db.executescript('''
          CREATE TABLE IF NOT EXISTS jobs(id TEXT PRIMARY KEY, data TEXT NOT NULL);
          CREATE TABLE IF NOT EXISTS results(job TEXT, url TEXT, data TEXT NOT NULL, PRIMARY KEY(job,url));
          CREATE TABLE IF NOT EXISTS events(id INTEGER PRIMARY KEY, job TEXT, data TEXT NOT NULL);
          CREATE TABLE IF NOT EXISTS settings(name TEXT PRIMARY KEY, value TEXT NOT NULL);
          CREATE TABLE IF NOT EXISTS frontier(
            job TEXT, url TEXT, kind TEXT, depth INTEGER, found_on TEXT,
            state TEXT DEFAULT 'queued', attempts INTEGER DEFAULT 0,
            next_at REAL DEFAULT 0, PRIMARY KEY(job,url));
          CREATE INDEX IF NOT EXISTS frontier_ready ON frontier(job,state,next_at,kind);
        ''')
        self.db.execute("UPDATE frontier SET state='queued' WHERE state='working'")
        self.db.commit()
        for job in self.jobs():
            if job['status'] in ('running', 'queued', 'waiting'):
                job['status'] = 'interrupted'
                self.save_job(job)

    def save_job(self, job):
        self.db.execute('INSERT OR REPLACE INTO jobs VALUES (?,?)', (job['id'], json.dumps(job)))
        self.db.commit()

    def jobs(self):
        return [json.loads(r[0]) for r in self.db.execute('SELECT data FROM jobs ORDER BY rowid DESC LIMIT 50')]

    def job(self, ident):
        row = self.db.execute('SELECT data FROM jobs WHERE id=?', (ident,)).fetchone()
        return json.loads(row[0]) if row else None

    def result(self, job, item):
        self.db.execute('INSERT OR REPLACE INTO results VALUES (?,?,?)', (job, item['url'], json.dumps(item)))
        self.db.commit()

    def result_count(self, job):
        return self.db.execute('SELECT count(*) FROM results WHERE job=?', (job,)).fetchone()[0]

    def has_result(self, job, url):
        return self.db.execute('SELECT 1 FROM results WHERE job=? AND url=?', (job, url)).fetchone() is not None

    def results(self, job, limit=100, offset=0):
        return [json.loads(r[0]) for r in self.db.execute(
            'SELECT data FROM results WHERE job=? ORDER BY rowid ASC LIMIT ? OFFSET ?',
            (job, min(max(limit, 1), 200), max(offset, 0)))]

    def enqueue(self, job, records):
        # A persistent work bound is not a fake result count. All items still
        # need network and media verification before entering results.
        remaining = 50000 - self.db.execute('SELECT count(*) FROM frontier WHERE job=?', (job,)).fetchone()[0]
        if remaining <= 0:
            return 0
        before = self.db.total_changes
        self.db.executemany('INSERT OR IGNORE INTO frontier(job,url,kind,depth,found_on) VALUES (?,?,?,?,?)',
                            [(job, r['url'], r['kind'], r.get('depth', 0), r.get('found_on', '')) for r in list(records)[:remaining]])
        count = self.db.total_changes - before
        self.db.commit()
        return count

    def claim(self, job, limit=8):
        rows = self.db.execute('''SELECT url,kind,depth,found_on,attempts FROM frontier
            WHERE job=? AND state='queued' AND next_at<=?
            ORDER BY CASE kind WHEN 'media' THEN 0 ELSE 1 END, rowid LIMIT ?''',
            (job, time.time(), limit)).fetchall()
        self.db.executemany("UPDATE frontier SET state='working',attempts=attempts+1 WHERE job=? AND url=?", [(job, r[0]) for r in rows])
        self.db.commit()
        return [dict(url=r[0], kind=r[1], depth=r[2], found_on=r[3], attempts=r[4] + 1) for r in rows]

    def finish(self, job, record, retry=False):
        retry = retry and record.get('attempts', 1) < 3
        self.db.execute('UPDATE frontier SET state=?,next_at=? WHERE job=? AND url=?',
                        ('queued' if retry else 'done', time.time() + 300 * record.get('attempts', 1) if retry else 0, job, record['url']))
        self.db.commit()

    def release(self, job, record):
        self.db.execute("UPDATE frontier SET state='queued',attempts=max(attempts-1,0),next_at=0 WHERE job=? AND url=?", (job, record['url']))
        self.db.commit()

    def queue_stats(self, job):
        rows = self.db.execute('SELECT state,count(*) FROM frontier WHERE job=? GROUP BY state', (job,)).fetchall()
        out = dict(rows)
        return {'pending': out.get('queued', 0), 'working': out.get('working', 0), 'done': out.get('done', 0), 'total': sum(out.values())}

    def setting(self, name):
        row = self.db.execute('SELECT value FROM settings WHERE name=?', (name,)).fetchone()
        return row[0] if row else ''

    def set_setting(self, name, value):
        self.db.execute('INSERT OR REPLACE INTO settings VALUES (?,?)', (name, value))
        self.db.commit()

    def event(self, job, kind, message):
        self.db.execute('INSERT INTO events(job,data) VALUES (?,?)', (job, json.dumps({'time': time.time(), 'kind': kind, 'message': message[:400]})))
        self.db.execute('DELETE FROM events WHERE job=? AND id NOT IN (SELECT id FROM events WHERE job=? ORDER BY id DESC LIMIT 200)', (job, job))
        self.db.commit()

    def events(self, job):
        return [json.loads(r[0]) for r in self.db.execute('SELECT data FROM events WHERE job=? ORDER BY id DESC LIMIT 100', (job,))]

    def close(self):
        self.db.close()
