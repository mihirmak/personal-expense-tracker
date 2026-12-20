"""Times the report queries on a large synthetic ledger (user 1: N rows, user 2: N/3 rows) through the real views.

Usage: python3 scripts/bench_reports.py [rows]   (default 300000; needs only the Python standard library)
Measured on a laptop-class machine: ~0.1 s for the Money-flow query at 67k rows, ~0.9 s at 400k rows (linear, indexes used).
"""
import random, sqlite3, sys, time, re, pathlib
N = int(sys.argv[1]) if len(sys.argv) > 1 else 300_000
ROOT = pathlib.Path(__file__).resolve().parent.parent
MIG = ROOT / 'backend/src/main/resources/db/migration'
c = sqlite3.connect(':memory:')
c.execute('PRAGMA foreign_keys=ON')
# V8 and V14 are Java re-keying migrations (no-ops on an empty database); the SQL ones are replayed in order.
for _, p in sorted((int(re.match(r'V(\d+)__', f.name).group(1)), f) for f in MIG.glob('V*__*.sql')):
    c.executescript(p.read_text())
c.isolation_level = None
rnd = random.Random(7)
c.execute("insert into users (name) values ('U2')")
for u in (1, 2):
    for k, kind in enumerate(['savings', 'savings', 'credit_card', 'credit_card']):
        c.execute("insert into accounts (user_id, institution, kind, display_name) values (?, 'X', ?, ?)", (u, kind, f'A{u}{k}'))
accts = {u: [r[0] for r in c.execute('select id from accounts where user_id=?', (u,))] for u in (1, 2)}
cats = [r[0] for r in c.execute('select id from categories limit 30')]
types = ['expense'] * 70 + ['income'] * 4 + ['refund'] * 2 + ['self_transfer'] * 6 + ['cc_payment'] * 5 + ['fee'] * 3 + ['interest'] * 2 + ['investment'] * 6 + ['investment_redemption'] * 2
invs = {}
for u in (1, 2):
    invs[u] = []
    for k in range(40):
        c.execute("insert into investments (user_id, kind, institution, name, external_ref_hash, opening_invested_paise, source) values (?,?,?,?,?,?,?)", (u, rnd.choice(['mutual_fund', 'stocks', 'fd']), 'X', f'H{u}{k}', f'h{u}{k}', 0, 'manual'))
        invs[u].append(c.execute('select last_insert_rowid()').fetchone()[0])
rows = []
n = 0
for u, cnt in ((1, N), (2, N // 3)):
    for i in range(cnt):
        t = rnd.choice(types)
        a = rnd.choice(accts[u])
        d = f'{2017 + rnd.randrange(10)}-{1 + rnd.randrange(12):02d}-{1 + rnd.randrange(28):02d}'
        inv = rnd.choice(invs[u]) if t.startswith('investment') else None
        direction = 'credit' if t in ('income', 'refund', 'interest', 'investment_redemption') else 'debit'
        n += 1
        rows.append((a, 'manual', d, rnd.randrange(100, 5_000_000), direction, t, inv, rnd.choice(cats), f'k{n}'))
c.execute('begin')
c.executemany("insert into transactions (account_id, source, txn_date, amount_paise, direction, txn_type, investment_id, category_id, dedupe_key) values (?,?,?,?,?,?,?,?,?)", rows)
c.execute('commit')
print('rows', c.execute('select count(*) from transactions').fetchone()[0])

def jstr(path, name):
    s = pathlib.Path(path).read_text()
    m = re.search(name + r'\s*=\s*"""\n((?:.|\n)*?)"""', s)
    return m.group(1)
API = str(ROOT / 'backend/src/main/java/com/mihir/expenses/api') + '/'
flow = jstr(API + 'ReportController.java', 'FLOW_SQL')
per = pathlib.Path(API + 'PeriodReportController.java').read_text()
sums = re.search(r'SUMS\s*=\s*"""\n((?:.|\n)*?)"""', per)
qs = {'money-flow (all months, user 1)': (flow, (1,))}
if sums:
    s = sums.group(1)
    qs['period totals (1 year)'] = (f"SELECT {s} FROM v_txn_effect e WHERE e.user_id = ? AND e.txn_date >= ? AND e.txn_date < ?", (1, '2024-01-01', '2025-01-01'))
    qs['period by month (1 year)'] = (f"SELECT e.month AS month, {s} FROM v_txn_effect e WHERE e.user_id = ? AND e.txn_date >= ? AND e.txn_date < ? GROUP BY e.month", (1, '2024-01-01', '2025-01-01'))
qs['transactions page (limit 100)'] = ("SELECT t.* FROM transactions t JOIN accounts a ON a.id=t.account_id WHERE a.user_id=? AND t.deleted_at IS NULL ORDER BY t.txn_date DESC, t.id DESC LIMIT 100 OFFSET 0", (1,))
qs['holding txns (one holding)'] = ("SELECT * FROM v_holding_txn WHERE user_id=? AND investment_id=?", (1, invs[1][0]))
worst = 0
for name, (q, p) in qs.items():
    ts = []
    for _ in range(3):
        t0 = time.perf_counter(); r = c.execute(q, p).fetchall(); ts.append(time.perf_counter() - t0)
    ms = sorted(ts)[1] * 1000; worst = max(worst, ms)
    print(f'{ms:9.0f} ms  {name}  ({len(r)} rows)')
print('WORST', round(worst), 'ms')
