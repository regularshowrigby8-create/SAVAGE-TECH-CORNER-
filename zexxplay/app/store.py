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
        ''')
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

    def results(self, job):
        return [json.loads(r[0]) for r in self.db.execute('SELECT data FROM results WHERE job=? ORDER BY rowid DESC LIMIT 200', (job,))]

    def event(self, job, kind, message):
        self.db.execute('INSERT INTO events(job,data) VALUES (?,?)', (job, json.dumps({'time': time.time(), 'kind': kind, 'message': message[:400]})))
        self.db.execute('DELETE FROM events WHERE job=? AND id NOT IN (SELECT id FROM events WHERE job=? ORDER BY id DESC LIMIT 200)', (job, job))
        self.db.commit()

    def events(self, job):
        return [json.loads(r[0]) for r in self.db.execute('SELECT data FROM events WHERE job=? ORDER BY id DESC LIMIT 100', (job,))]

    def close(self):
        self.db.close()
