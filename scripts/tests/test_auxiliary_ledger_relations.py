"""Relational invariants on the generated Room schema, not Android timing tests."""
import json
from pathlib import Path
import sqlite3
import unittest

ASSETS = Path(__file__).resolve().parents[2] / 'infrastructure/storage/src/androidTest/assets'


class AuxiliaryLedgerRelationsTest(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(':memory:')
        self.addCleanup(self.db.close)
        self.db.execute('PRAGMA foreign_keys=ON')
        for name in ('reminder.ReminderDatabase', 'scheduled.ScheduledAgentDatabase'):
            schema = json.loads((ASSETS / ('com.hilex.core.storage.' + name) / '1.json').read_text())
            for table in schema['database']['entities']:
                for item in [table, *table.get('indices', [])]:
                    self.db.execute(item['createSql'].replace('${TABLE_NAME}', table['tableName']))

    def insert(self, table, **data):
        for _, name, datatype, required, default, _ in self.db.execute('PRAGMA table_info(' + table + ')'):
            if required and default is None and name not in data:
                data[name] = 0 if datatype == 'INTEGER' else ''
        slots = ','.join('?' for _ in data)
        self.db.execute(f"INSERT INTO {table} ({','.join(data)}) VALUES ({slots})", tuple(data.values()))

    def test_scheduled_history_cannot_change_parent_revision_or_lose_parent(self):
        key = dict(ruleId='r', revision=1, dueAt=42)
        with self.assertRaises(sqlite3.IntegrityError):
            self.insert('scheduled_occurrences', **key)
        self.insert('scheduled_rules', id='r')
        self.insert('scheduled_occurrences', **key)
        with self.assertRaises(sqlite3.IntegrityError):
            self.insert('scheduled_attempts', id='wrong-revision', **(key | {'revision': 2}))
        self.insert('scheduled_attempts', id='first', **key)
        self.insert('scheduled_attempts', id='explicit-retry', **key)
        self.db.execute("UPDATE scheduled_rules SET revision=2 WHERE id='r'")
        for table in ('scheduled_rules', 'scheduled_occurrences'):
            with self.assertRaises(sqlite3.IntegrityError):
                self.db.execute('DELETE FROM ' + table)
        self.assertEqual(2, self.db.execute('SELECT count(*) FROM scheduled_attempts').fetchone()[0])

    def test_reminder_edit_preserves_occurrences_and_explicit_deletion_removes_only_its_events(self):
        for rid in ('keep', 'remove'):
            self.insert('reminders', id=rid)
            self.insert('reminder_events', reminderId=rid, revision=1, dueAt=42)
        self.db.execute("UPDATE reminders SET revision=2 WHERE id='keep'")
        self.db.execute("DELETE FROM reminders WHERE id='remove'")
        self.assertEqual([('keep', 1)], self.db.execute('SELECT reminderId, revision FROM reminder_events').fetchall())
        with self.assertRaises(sqlite3.IntegrityError):
            self.insert('reminder_events', reminderId='remove', revision=2, dueAt=42)
