"""Original multi-file practice projects with individually checked seeded defects."""
import json
from pathlib import Path
import subprocess
import sys
import tempfile


def run(files, cases):
    with tempfile.TemporaryDirectory() as temp:
        directory = Path(temp)
        for name, source in files.items():
            path = directory / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(source, encoding='utf-8')
        inputs = [json.dumps(case, separators=(',', ':')) + '\n' for case in cases]
        harness = "import json,sys\nfrom service import solve\nfor line in sys.stdin:\n print(json.dumps(solve(json.loads(line)),sort_keys=True,separators=(',', ':')))"
        result = subprocess.run([sys.executable, '-c', harness], input=''.join(inputs), text=True,
                                capture_output=True, timeout=10, cwd=directory, check=True)
        outputs = result.stdout.splitlines(keepends=True)
        if len(outputs) != len(inputs):
            raise ValueError('Unexpected number of project responses')
        return list(zip(inputs, outputs))


def mutate(files, defects):
    result = dict(files)
    for name, before, after in defects:
        if result[name].count(before) != 1:
            raise ValueError(f'Invalid mutation in {name}: {before!r}')
        result[name] = result[name].replace(before, after, 1)
    return result


def exercise(slug, name, difficulty, minutes, statement, reference, defects, public, hidden):
    public_tests = run(reference, public)
    hidden_tests = run(reference, hidden)
    for index, defect in enumerate(defects, 1):
        if run(mutate(reference, [defect]), hidden) == hidden_tests:
            raise ValueError(f'{slug}: hidden tests miss defect {index}')
    buggy = mutate(reference, defects)
    if run(buggy, public) == public_tests:
        raise ValueError(f'{slug}: public examples do not expose a failure')
    return {'slug': slug, 'name': name, 'difficulty': difficulty, 'minutes': minutes, 'statement': statement,
            'files': buggy, 'reference': reference, 'editable': [path for path in buggy if path.endswith('.py') and path != 'main.py'],
            'public': public_tests, 'hidden': hidden_tests, 'bug_count': len(defects)}


ENTRY = '''import json
from service import solve

def main():
    request = json.loads(input())
    print(json.dumps(solve(request), sort_keys=True, separators=(',', ':')))

if __name__ == '__main__':
    main()
'''


def cart():
    def order(items, coupon='', customer='regular', shipping='standard'):
        return {'items': [{'unit_cents': u, 'quantity': q, 'taxable': tax} for u, q, tax in items],
                'coupon': coupon, 'customer': customer, 'shipping': shipping}

    reference = {
        'main.py': ENTRY,
        'service.py': '''from pricing import line_total, tax_amount
from discounts import discount_amount, taxable_after_discount
from shipping import shipping_fee

def solve(order):
    items = order['items']
    subtotal = sum(line_total(item) for item in items)
    taxable = sum(line_total(item) for item in items if item['taxable'])
    discount = discount_amount(subtotal, order.get('coupon', ''), order.get('customer', 'regular'))
    net = subtotal - discount
    taxable_net = taxable_after_discount(subtotal, taxable, discount)
    tax = tax_amount(taxable_net)
    shipping = shipping_fee(net, order.get('shipping', 'standard'))
    return {'subtotal': subtotal, 'discount': discount, 'taxable': taxable_net,
            'tax': tax, 'shipping': shipping, 'total': net + tax + shipping}
''',
        'pricing.py': '''def line_total(item):
    unit_price, quantity = item['unit_cents'], item['quantity']
    gross = unit_price * quantity
    if quantity >= 5:
        gross = gross * 95 // 100
    return gross

def tax_amount(taxable):
    return taxable * 8 // 100
''',
        'discounts.py': '''def discount_amount(subtotal, coupon, customer):
    coupon = coupon.strip().upper()
    customer = customer.strip().lower()
    if coupon == 'SAVE10' and subtotal >= 1000:
        return subtotal * 10 // 100
    if coupon == 'MEMBER' and customer == 'member':
        return subtotal * 15 // 100
    return 0

def taxable_after_discount(subtotal, taxable, discount):
    if subtotal == 0:
        return 0
    allocated = taxable * discount // subtotal
    return taxable - allocated
''',
        'shipping.py': '''def shipping_fee(net, method):
    if method == 'express':
        return 1200
    if net >= 5000:
        return 0
    return 500
''',
        'README.md': '''# Checkout service
Run `python main.py` with one JSON order on stdin. The response is one JSON object.
The pricing, promotions and shipping modules are independent services.
All monetary values use integer cents.
''',
    }
    defects = [
        ('pricing.py', 'quantity >= 5', 'quantity > 5'),
        ('pricing.py', 'taxable * 8 // 100', '(taxable * 8 + 50) // 100'),
        ('discounts.py', 'coupon.strip().upper()', 'coupon.upper()'),
        ('discounts.py', 'subtotal >= 1000', 'subtotal > 1000'),
        ('discounts.py', 'taxable * discount // subtotal', 'min(taxable, discount)'),
        ('shipping.py', "if method == 'express':\n        return 1200\n    if net >= 5000:\n        return 0", "if net >= 5000:\n        return 0\n    if method == 'express':\n        return 1200"),
    ]
    statement = '''## Checkout pricing service
An online store has a regression in its checkout calculator. Investigate the pricing, discount and shipping modules. Preserve the existing JSON contract and repair the implementation.

## Rules
- Item prices are in cents. Each line is price × quantity. A line with at least 5 units receives 5% off the line total, rounding down.
- Coupon codes and customer type ignore surrounding whitespace and letter case. SAVE10 gives 10% off a cart subtotal of 1000 cents or more. MEMBER gives 15% off for members. Only one coupon applies; an unknown or ineligible coupon gives no discount.
- Allocate the order discount to taxable items proportionally: floor(taxable subtotal × discount / subtotal). The remaining taxable amount is taxed at 8%, rounded down. A zero subtotal has zero taxable amount.
- Standard shipping is 500 cents and is free on a net subtotal of at least 5000 cents. Express is always 1200 cents, even when standard shipping would be free.
- Return the integer subtotal, discount, taxable amount after discount, tax, shipping and total. The total is net subtotal + tax + shipping.

## Input and output
One JSON order on stdin, with items (unit_cents, quantity, taxable), coupon, customer and shipping. Input quantities are positive, prices are non-negative, and shipping is standard or express. Use the existing entry point and return the same JSON keys. Do not hardcode examples.

## Your task
The defects are spread across the modules. Use the public cases to reproduce failures and reason about additional boundary cases. Hidden tests check pricing, promotions and shipping together.'''
    public = [order([(250, 2, True), (400, 1, False)]), order([(200, 5, True)], 'SAVE10')]
    hidden = [order([(300, 5, False)]), order([(1000, 1, False)], 'SAVE10'), order([(1200, 1, False)], ' save10 '),
              order([(1100, 1, True), (900, 1, False)], 'SAVE10'), order([(99, 1, True)]), order([(6000, 1, False)], shipping='express'),
              order([(5100, 1, True)], 'SAVE10'), order([(400, 2, False)], 'MEMBER', 'member'), order([], 'SAVE10'),
              order([(230, 7, True), (601, 2, False)], 'MEMBER', 'regular')]
    return exercise('debug-shopping-cart','Checkout Pricing Service','MEDIUM',45,statement,reference,defects,public,hidden)


def inventory():
    def event(id, sku, time, kind, quantity): return {'id': id, 'sku': sku, 'time': time, 'kind': kind, 'quantity': quantity}
    def day(opening, events, reorder): return {'opening': opening, 'events': events, 'thresholds': reorder}
    reference = {
        'main.py': ENTRY,
        'service.py': '''from records import normalize, ordered_events
from stock import apply_event
from reporting import restock_list

def solve(data):
    stock = {}
    for name, count in data['opening'].items():
        sku = normalize(name)
        stock[sku] = stock.get(sku, 0) + count
    rejected = []
    for event in ordered_events(data['events']):
        if not apply_event(stock, event, normalize(event['sku'])):
            rejected.append(event['id'])
    return {'stock': stock, 'rejected': rejected, 'reorder': restock_list(stock, data['thresholds'])}
''',
        'records.py': '''def normalize(sku):
    return sku.strip().upper()

def ordered_events(events):
    seen = set()
    ordered = sorted(events, key=lambda event: event['time'])
    for event in ordered:
        key = event['id']
        if key in seen:
            continue
        seen.add(key)
        yield event
''',
        'stock.py': '''def apply_event(stock, event, sku):
    amount = event['quantity']
    current = stock.get(sku, 0)
    if event['kind'] == 'receive':
        stock[sku] = current + amount
    elif event['kind'] == 'ship':
        if current < amount:
            return False
        stock[sku] = current - amount
    elif event['kind'] == 'adjust':
        stock[sku] = amount
    return True
''',
        'reporting.py': '''from records import normalize

def restock_list(stock, thresholds):
    normalized = {normalize(sku): count for sku, count in thresholds.items()}
    return sorted(sku for sku, threshold in normalized.items() if stock.get(sku, 0) <= threshold)
''',
        'README.md': '''# Warehouse inventory ledger
The program reads one JSON object with opening stock, warehouse events and reorder thresholds.
The modules cover event normalization, inventory transactions and reporting.
''',
    }
    defects = [
        ('records.py', 'sku.strip().upper()', 'sku.upper()'),
        ('records.py', "sorted(events, key=lambda event: event['time'])", 'events'),
        ('records.py', "key = event['id']", "key = (event['id'], normalize(event['sku']))"),
        ('stock.py', 'current < amount', 'current <= amount'),
        ('stock.py', 'stock[sku] = amount', 'stock[sku] = current + amount'),
        ('reporting.py', 'stock.get(sku, 0) <= threshold', 'stock.get(sku, 0) < threshold'),
    ]
    statement = '''## Warehouse inventory ledger
Scanned warehouse events sometimes arrive out of order or are duplicated. The service produces a stock ledger and low-stock report. Several edge cases give incorrect reports.

## Rules
- SKU names are case-insensitive and surrounding spaces are ignored. Use uppercase normalized keys. If opening stock contains multiple spellings of one SKU, sum their amounts.
- Process events by ascending integer timestamp. For equal timestamps preserve input order. Event IDs are globally unique: apply only the first event with that ID in chronological order, even if it is rejected.
- RECEIVE increases stock. SHIP decreases stock, rejecting the event if available stock is smaller than its quantity. The event kinds in input are lowercase. A shipment matching all available stock is valid. ADJUST sets the absolute quantity. Missing stock starts at zero; rejected shipments do not change the stock.
- Include every SKU present in the opening state or changed by an accepted event, including zero quantities. The rejected array lists rejected event IDs in processing order.
- A reorder threshold identifies a SKU that should be replenished when its final quantity is at or below the threshold. Include missing stock as zero, normalize threshold keys and return the reorder array alphabetically.

## Input and output
Read one JSON object with opening (SKU to quantity), events (id, sku, time, kind, quantity), and thresholds (SKU to threshold). All quantities and thresholds are non-negative integers. Return JSON containing stock, rejected and reorder. Preserve the existing entry point.

## Your task
Correct the behavior of the event parser, stock transactions and report generator. Public cases demonstrate the contract; hidden cases exercise timing, duplicates, stock boundaries and reporting.'''
    public = [day({'PEN': 6}, [event('a','PEN',1,'ship',2)], {'PEN': 2}),
              day({'A':3}, [event('a','A',1,'ship',3)], {'A':0})]
    hidden = [day({' pen ':3,'PEN':2}, [event('a','pen',1,'receive',1)], {' pen ':6}),
              day({},[event('ship','A',2,'ship',2),event('receive','A',1,'receive',3)],{}),
              day({},[event('duplicate','A',1,'receive',2),event('duplicate','B',2,'receive',4)],{}),
              day({'A':5},[event('exact','A',1,'ship',5)],{}),
              day({'A':5},[event('count','A',2,'adjust',2)],{}),
              day({'A':3},[],{'A':3}), day({},[event('retry','A',1,'ship',1),event('retry','B',2,'receive',3)],{'A':0}),
              day({'Z':1},[event('one','Z',0,'receive',2),event('two','Z',0,'ship',2)],{'Z':1,'X':2}),
              day({'A':1},[event('lost','B',3,'ship',2)],{'B':1}), day({'A':7},[event('adjust','A',3,'adjust',0)],{'A':0})]
    return exercise('debug-inventory-tracker','Warehouse Inventory Ledger','MEDIUM',50,statement,reference,defects,public,hidden)


def alerts():
    def reading(sensor,time,temp): return {'sensor':sensor,'time':time,'temp':temp}
    def batch(readings,threshold=30,minimum=2,gap=5): return {'readings':readings,'threshold':threshold,'min_samples':minimum,'max_gap':gap}
    reference = {
        'main.py': ENTRY,
        'service.py': '''from readings import group_readings
from streaks import longest_streak

def solve(data):
    groups = group_readings(data['readings'])
    results = []
    for sensor, series in sorted(groups.items()):
        best = longest_streak(series, data['threshold'], data['max_gap'])
        if best is not None and best['count'] >= data['min_samples']:
            results.append({'sensor': sensor, **best})
    return {'alerts': results}
''',
        'readings.py': '''def group_readings(readings):
    groups = {}
    for item in readings:
        sensor = item['sensor'].strip().upper()
        per_sensor = groups.setdefault(sensor, {})
        per_sensor[item['time']] = item['temp']
    return {sensor: sorted(samples.items()) for sensor, samples in groups.items()}
''',
        'streaks.py': '''def longest_streak(series, threshold, max_gap):
    best = None
    start = previous = None
    count = 0
    for timestamp, temperature in series:
        if temperature is None or temperature < threshold:
            start = previous = None
            count = 0
            continue
        if previous is None or timestamp - previous > max_gap:
            start, count = timestamp, 0
        count += 1
        previous = timestamp
        if best is None or count > best['count']:
            best = {'start': start, 'end': timestamp, 'count': count}
    return best
''',
        'README.md': '''# Greenhouse sensor alerts
Read one JSON batch of temperature readings. Group normalized sensors, deduplicate readings and find sustained hot periods.
The alert response is a JSON object containing a sorted alerts list.
''',
    }
    defects = [
        ('readings.py', "item['sensor'].strip().upper()", "item['sensor'].upper()"),
        ('readings.py', "per_sensor[item['time']] = item['temp']", "per_sensor.setdefault(item['time'], item['temp'])"),
        ('streaks.py', 'temperature < threshold', 'temperature <= threshold'),
        ('streaks.py', 'timestamp - previous > max_gap', 'timestamp - previous >= max_gap'),
        ('streaks.py', 'if temperature is None or temperature < threshold:', 'if temperature is None:\n            continue\n        if temperature < threshold:'),
        ('streaks.py', "count > best['count']", "count >= best['count']"),
    ]
    # The threshold and missing-sample mutations share a conditional. Apply the
    # missing-sample change first so both can coexist in the seeded project.
    defects[2],defects[4]=defects[4],defects[2]
    statement = '''## Greenhouse sensor alerts
A greenhouse monitoring service raises alerts for sustained high temperatures. Uploaded batches may have late readings, corrected duplicates and missing values. Repair the grouping and alert calculation while preserving the input/output contract.

## Rules
- Normalize sensor identifiers by trimming whitespace and converting to uppercase. Group independently for each sensor.
- A reading contains sensor, integer time and temperature (a number or null). For duplicate readings at the same sensor and time, use the last occurrence in input. Process each sensor by ascending time.
- A hot reading is at or above the configured threshold. A lower temperature or a null reading breaks the streak. The gap between consecutive hot readings may be at most max_gap; a larger gap starts a new streak.
- Choose the longest streak for each sensor. When several streaks have the same number of readings, select the earliest start. Emit an alert only if its count is at least min_samples.
- Return an object with an alerts array, ordered by sensor name. Each alert contains sensor, start, end and count (inclusive timestamps and number of readings).

## Input and output
One JSON object with threshold, min_samples, max_gap and readings. The supplied entry point reads and prints a single JSON line. Do not change its contract.

## Your task
Investigate timestamp reconciliation and streak boundaries. Fix the modules rather than special-casing the samples.'''
    public = [batch([reading('north',1,31),reading('north',3,32),reading('south',1,29),reading('south',4,31)]),
              batch([reading('north',3,31),reading('north',1,30)])]
    hidden = [batch([reading(' a ',1,31),reading('A',2,32)]),
              batch([reading('A',1,20),reading('A',2,35),reading('A',1,36)]),
              batch([reading('A',1,30),reading('A',2,30)]),
              batch([reading('A',1,31),reading('A',6,32)]),
              batch([reading('A',1,31),reading('A',2,None),reading('A',3,32)]),
              batch([reading('A',1,31),reading('A',2,31),reading('A',3,20),reading('A',4,31),reading('A',5,31)]),
              batch([reading('B',9,33),reading('a',8,31),reading('B',5,34),reading('A',5,35)]),
              batch([reading('A',1,35),reading('A',8,35)]), batch([],minimum=1), batch([reading('A',1,35)],minimum=1)]
    return exercise('debug-temperature-alerts','Greenhouse Sensor Alerts','MEDIUM',45,statement,reference,defects,public,hidden)


def exercises():
    return [cart(), inventory(), alerts()]

if __name__ == '__main__':
    for project in exercises():
        print(f"{project['name']}: {project['bug_count']} independently detected defects, {len(project['public'])} public and {len(project['hidden'])} hidden tests")
