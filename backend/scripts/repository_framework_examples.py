"""Equivalent framework projects, sharing one problem's JSON contract and test bundle."""
from repository_practice_examples import mutate
import json
import re

FASTAPI_MAIN = '''import json
from fastapi import FastAPI
from service import solve

app = FastAPI()

@app.post('/evaluate')
async def evaluate(payload: dict):
    return solve(payload)

if __name__ == '__main__':
    # Dispatch a complete ASGI request without opening a listening socket.
    body = input().encode()
    messages = []
    async def receive():
        return {'type': 'http.request', 'body': body, 'more_body': False}
    async def send(message):
        messages.append(message)
    scope = {'type':'http','asgi':{'version':'3.0'},'http_version':'1.1',
             'method':'POST','scheme':'http','path':'/evaluate','raw_path':b'/evaluate',
             'query_string':b'','root_path':'','headers':[(b'content-type',b'application/json')],
             'server':('test',80),'client':('test',1234)}
    request = app(scope, receive, send)
    try:
        request.send(None)
    except StopIteration:
        pass
    else:
        request.close()
        raise RuntimeError('This request requires an unsupported external async operation')
    if messages[0]['status'] != 200:
        raise RuntimeError('Request failed')
    result = b''.join(message.get('body',b'') for message in messages if message['type']=='http.response.body')
    print(json.dumps(json.loads(result), sort_keys=True, separators=(',', ':')))
'''

EXPRESS_MAIN = '''const express = require('express');
const mocks = require('node-mocks-http');
const fs = require('node:fs');
const { solve } = require('./service');
const router = express.Router();
router.post('/evaluate', (req, res) => res.json(solve(req.body)));
const app = express();
app.use(express.json());
app.use(router);
module.exports = app;

function canonical(value) {
  if (Array.isArray(value)) return value.map(canonical);
  if (value !== null && typeof value === 'object') {
    return Object.fromEntries(Object.keys(value).sort().map(key => [key, canonical(value[key])]));
  }
  return value;
}
if (require.main === module) {
  const request = mocks.createRequest({method: 'POST', url: '/evaluate', body: JSON.parse(fs.readFileSync(0, 'utf8'))});
  const response = mocks.createResponse();
  router.handle(request, response, error => { if (error) throw error; });
  if (response.statusCode !== 200) throw Error('Request failed');
  console.log(JSON.stringify(canonical(response._getJSONData())));
}
'''

SPRING_MAIN = '''import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.web.bind.annotation.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import java.util.Map;

@SpringBootConfiguration
@EnableAutoConfiguration
@Import(EvaluationController.class)
public class Main {
    public static void main(String[] args) throws Exception {
        if (args.length > 0 && args[0].equals("serve")) {
            SpringApplication.run(Main.class, args);
            return;
        }
        var output = System.out;
        System.setOut(System.err);
        var mapper = new ObjectMapper().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
        var mvc = MockMvcBuilders.standaloneSetup(new EvaluationController()).build();
        var response = mvc.perform(post("/evaluate").contentType("application/json").content(System.in.readAllBytes())).andReturn().getResponse();
        if (response.getStatus() != 200) throw new IllegalStateException("Request failed: " + response.getStatus());
        output.println(mapper.writeValueAsString(mapper.readValue(response.getContentAsString(), Object.class)));
    }
}

@RestController
class EvaluationController {
    @PostMapping("/evaluate")
    public Map<String,Object> evaluate(@RequestBody Map<String,Object> payload) {
        return Service.solve(payload);
    }
}
'''

JAVA_UTIL = '''import java.util.*;

final class Data {
    private Data() {}
    static int number(Object value) { return ((Number)value).intValue(); }
    static int number(Map<String,Object> value, String key) { return number(value.get(key)); }
    static String text(Map<String,Object> value, String key) { return (String)value.get(key); }
    @SuppressWarnings("unchecked")
    static Map<String,Object> object(Object value) { return (Map<String,Object>)value; }
    @SuppressWarnings("unchecked")
    static List<Map<String,Object>> rows(Object value) { return (List<Map<String,Object>>)value; }
}
'''

def variant(reference, defects, entry, locked):
    return {'entrypoint': entry, 'editablePaths': [name for name in reference if name not in locked],
            'restrictedPaths': locked, 'files': mutate(reference, defects), 'reference': reference,
            'defects': defects}


def fastapi(project):
    reference = dict(project['reference'])
    reference['main.py'] = FASTAPI_MAIN
    reference['README.md'] = '# FastAPI\nThe POST /evaluate endpoint receives the shared JSON request. The supplied judge entrypoint dispatches requests directly through ASGI.\n'
    files = dict(project['files'])
    files['main.py'] = reference['main.py']; files['README.md'] = reference['README.md']
    return {'entrypoint':'main.py','editablePaths':project['editable'],'restrictedPaths':['main.py','README.md'], 'files':files,'reference':reference}


def express_cart():
    files = {
        'service.js': '''const { lineTotal, taxAmount } = require('./pricing');
const { discountAmount, taxableAfterDiscount } = require('./discounts');
const { shippingFee } = require('./shipping');
function solve(order) {
  const subtotal = order.items.reduce((sum, item) => sum + lineTotal(item), 0);
  const taxable = order.items.filter(item => item.taxable).reduce((sum, item) => sum + lineTotal(item), 0);
  const discount = discountAmount(subtotal, order.coupon ?? '', order.customer ?? 'regular');
  const net = subtotal - discount;
  const taxableNet = taxableAfterDiscount(subtotal, taxable, discount);
  const tax = taxAmount(taxableNet);
  const shipping = shippingFee(net, order.shipping ?? 'standard');
  return {subtotal, discount, taxable: taxableNet, tax, shipping, total: net + tax + shipping};
}
module.exports = { solve };
''',
        'pricing.js': '''function lineTotal(item) {
  const gross = item.unit_cents * item.quantity;
  return item.quantity >= 5 ? Math.floor(gross * 95 / 100) : gross;
}
function taxAmount(taxable) { return Math.floor(taxable * 8 / 100); }
module.exports = { lineTotal, taxAmount };
''',
        'discounts.js': '''function discountAmount(subtotal, coupon, customer) {
  coupon = coupon.trim().toUpperCase();
  customer = customer.trim().toLowerCase();
  if (coupon === 'SAVE10' && subtotal >= 1000) return Math.floor(subtotal * 10 / 100);
  if (coupon === 'MEMBER' && customer === 'member') return Math.floor(subtotal * 15 / 100);
  return 0;
}
function taxableAfterDiscount(subtotal, taxable, discount) {
  return subtotal ? taxable - Math.floor(taxable * discount / subtotal) : 0;
}
module.exports = { discountAmount, taxableAfterDiscount };
''',
        'shipping.js': '''function shippingFee(net, method) {
  if (method === 'express') return 1200;
  if (net >= 5000) return 0;
  return 500;
}
module.exports = { shippingFee };
'''}
    defects = [('pricing.js','quantity >= 5','quantity > 5'),('pricing.js','taxable * 8 / 100','(taxable * 8 + 50) / 100'),('discounts.js','coupon.trim().toUpperCase()','coupon.toUpperCase()'),('discounts.js','subtotal >= 1000','subtotal > 1000'),('discounts.js','Math.floor(taxable * discount / subtotal)','Math.min(taxable, discount)'),('shipping.js',"if (method === 'express') return 1200;\n  if (net >= 5000) return 0;","if (net >= 5000) return 0;\n  if (method === 'express') return 1200;")]
    return files,defects


def express_inventory():
    files = {'service.js': '''const { normalize, orderedEvents } = require('./records');
const { applyEvent, restockList } = require('./stock');
function solve(data) {
  const stock = Object.create(null), rejected = [];
  for (const [name, count] of Object.entries(data.opening)) {
    const sku = normalize(name); stock[sku] = (stock[sku] ?? 0) + count;
  }
  for (const event of orderedEvents(data.events)) {
    if (!applyEvent(stock, event, normalize(event.sku))) rejected.push(event.id);
  }
  return {stock, rejected, reorder: restockList(stock, data.thresholds)};
}
module.exports = { solve };
''','records.js': '''const normalize = sku => sku.trim().toUpperCase();
function* orderedEvents(events) {
  const seen = new Set();
  for (const event of [...events].sort((a,b) => a.time-b.time)) {
    const key = event.id;
    if (seen.has(key)) continue;
    seen.add(key); yield event;
  }
}
module.exports = { normalize, orderedEvents };
''','stock.js': '''const { normalize } = require('./records');
function applyEvent(stock, event, sku) {
  const amount = event.quantity, current = stock[sku] ?? 0;
  if (event.kind === 'receive') stock[sku] = current + amount;
  else if (event.kind === 'ship') {
    if (current < amount) return false;
    stock[sku] = current - amount;
  } else if (event.kind === 'adjust') stock[sku] = amount;
  return true;
}
function restockList(stock, thresholds) {
  const normalized = Object.fromEntries(Object.entries(thresholds).map(([sku,count]) => [normalize(sku),count]));
  return Object.keys(normalized).filter(sku => (stock[sku] ?? 0) <= normalized[sku]).sort();
}
module.exports = { applyEvent, restockList };
'''}
    defects=[('records.js','sku.trim().toUpperCase()','sku.toUpperCase()'),('records.js','[...events].sort((a,b) => a.time-b.time)','events'),('records.js','const key = event.id;','const key = event.id + ":" + normalize(event.sku);'),('stock.js','current < amount','current <= amount'),('stock.js','stock[sku] = amount','stock[sku] = current + amount'),('stock.js','<= normalized[sku]','< normalized[sku]')]
    return files,defects


def express_alerts():
    files={'service.js': '''const { groupReadings } = require('./readings');
const { longestStreak } = require('./streaks');
function solve(data) {
  const groups = groupReadings(data.readings), alerts = [];
  for (const sensor of [...groups.keys()].sort()) {
    const best = longestStreak(groups.get(sensor), data.threshold, data.max_gap);
    if (best && best.count >= data.min_samples) alerts.push({sensor, ...best});
  }
  return {alerts};
}
module.exports = { solve };
''','readings.js': '''function groupReadings(readings) {
  const groups = new Map();
  for (const item of readings) {
    const sensor = item.sensor.trim().toUpperCase();
    if (!groups.has(sensor)) groups.set(sensor, new Map());
    const samples = groups.get(sensor);
    samples.set(item.time, item.temp);
  }
  return new Map([...groups].map(([sensor,samples]) => [sensor, [...samples].sort((a,b) => a[0]-b[0])]));
}
module.exports = { groupReadings };
''','streaks.js': '''function longestStreak(series, threshold, maxGap) {
  let best = null, start = null, previous = null, count = 0;
  for (const [time, temp] of series) {
    if (temp === null || temp < threshold) { previous = null; count = 0; continue; }
    if (previous === null || time - previous > maxGap) { start = time; count = 0; }
    previous = time; count++;
    if (!best || count > best.count) best = {start, end: time, count};
  }
  return best;
}
module.exports = { longestStreak };
'''}
    defects=[('readings.js','item.sensor.trim().toUpperCase()','item.sensor.toUpperCase()'),('readings.js','samples.set(item.time, item.temp);','if (!samples.has(item.time)) samples.set(item.time, item.temp);'),('streaks.js','if (temp === null || temp < threshold)','if (temp === null) continue;\n    if (temp < threshold)'),('streaks.js','temp < threshold','temp <= threshold'),('streaks.js','time - previous > maxGap','time - previous >= maxGap'),('streaks.js','count > best.count','count >= best.count')]
    return files,defects


def spring_cart():
    files={'Service.java': '''import java.util.*;
class Service {
    static Map<String,Object> solve(Map<String,Object> order) {
        var items = Data.rows(order.get("items"));
        int subtotal = items.stream().mapToInt(Pricing::lineTotal).sum();
        int taxable = items.stream().filter(i -> Boolean.TRUE.equals(i.get("taxable"))).mapToInt(Pricing::lineTotal).sum();
        int discount = Discounts.amount(subtotal, (String)order.getOrDefault("coupon", ""), (String)order.getOrDefault("customer", "regular"));
        int net = subtotal - discount;
        int taxableNet = Discounts.taxableAfterDiscount(subtotal, taxable, discount);
        int tax = Pricing.taxAmount(taxableNet);
        int shipping = Pricing.shipping(net, (String)order.getOrDefault("shipping", "standard"));
        return Map.of("subtotal",subtotal,"taxable",taxableNet,"discount",discount,"tax",tax,"shipping",shipping,"total",net+tax+shipping);
    }
}
''','Pricing.java': '''import java.util.Map;
class Pricing {
    static int lineTotal(Map<String,Object> item) {
        int quantity = Data.number(item,"quantity"), gross = Data.number(item,"unit_cents") * quantity;
        return quantity >= 5 ? gross * 95 / 100 : gross;
    }
    static int taxAmount(int taxable) { return taxable * 8 / 100; }
    static int shipping(int net, String method) {
        if (method.equals("express")) return 1200;
        if (net >= 5000) return 0;
        return 500;
    }
}
''','Discounts.java': '''import java.util.Locale;
class Discounts {
    static int amount(int subtotal, String coupon, String customer) {
        coupon = coupon.strip().toUpperCase(Locale.ROOT);
        customer = customer.strip().toLowerCase(Locale.ROOT);
        if (coupon.equals("SAVE10") && subtotal >= 1000) return subtotal * 10 / 100;
        if (coupon.equals("MEMBER") && customer.equals("member")) return subtotal * 15 / 100;
        return 0;
    }
    static int taxableAfterDiscount(int subtotal, int taxable, int discount) {
        return subtotal == 0 ? 0 : taxable - taxable * discount / subtotal;
    }
}
'''}
    defects=[('Pricing.java','quantity >= 5','quantity > 5'),('Pricing.java','taxable * 8 / 100','(taxable * 8 + 50) / 100'),('Discounts.java','coupon.strip().toUpperCase','coupon.toUpperCase'),('Discounts.java','subtotal >= 1000','subtotal > 1000'),('Discounts.java','taxable - taxable * discount / subtotal','taxable - Math.min(taxable,discount)'),('Pricing.java','if (method.equals("express")) return 1200;\n        if (net >= 5000) return 0;','if (net >= 5000) return 0;\n        if (method.equals("express")) return 1200;')]
    return files,defects


def spring_inventory():
    files={'Service.java': '''import java.util.*;
class Service {
    static Map<String,Object> solve(Map<String,Object> data) {
        var stock = new TreeMap<String,Integer>();
        var rejected = new ArrayList<String>();
        Data.object(data.get("opening")).forEach((sku,count) -> stock.merge(Records.normalize(sku),Data.number(count),Integer::sum));
        for (var event : Records.ordered(Data.rows(data.get("events")))) {
            if (!Stock.apply(stock,event,Records.normalize(Data.text(event,"sku")))) rejected.add(Data.text(event,"id"));
        }
        return Map.of("stock",stock,"rejected",rejected,"reorder",Stock.reorder(stock,Data.object(data.get("thresholds"))));
    }
}
''','Records.java': '''import java.util.*;
class Records {
    static String normalize(String sku) { return sku.strip().toUpperCase(Locale.ROOT); }
    static List<Map<String,Object>> ordered(List<Map<String,Object>> events) {
        var sorted = new ArrayList<>(events);
        sorted.sort(Comparator.comparingInt(event -> Data.number(event,"time")));
        Set<String> seen = new HashSet<>();
        return sorted.stream().filter(event -> seen.add(Data.text(event,"id"))).toList();
    }
}
''','Stock.java': '''import java.util.*;
class Stock {
    static boolean apply(Map<String,Integer> stock, Map<String,Object> event, String sku) {
        int amount = Data.number(event,"quantity"), current = stock.getOrDefault(sku,0);
        switch (Data.text(event,"kind")) {
            case "receive" -> stock.put(sku,current+amount);
            case "ship" -> { if (current < amount) return false; stock.put(sku,current-amount); }
            case "adjust" -> stock.put(sku,amount);
        }
        return true;
    }
    static List<String> reorder(Map<String,Integer> stock, Map<String,Object> thresholds) {
        var normalized = new TreeMap<String,Integer>();
        thresholds.forEach((sku,count) -> normalized.put(Records.normalize(sku),Data.number(count)));
        return normalized.entrySet().stream().filter(item -> stock.getOrDefault(item.getKey(),0) <= item.getValue()).map(Map.Entry::getKey).toList();
    }
}
'''}
    defects=[('Records.java','sku.strip().toUpperCase','sku.toUpperCase'),('Records.java','sorted.sort(Comparator.comparingInt(event -> Data.number(event,"time")));','// Events are assumed to arrive in order.'),('Records.java','seen.add(Data.text(event,"id"))','seen.add(Data.text(event,"id") + ":" + normalize(Data.text(event,"sku")))'),('Stock.java','current < amount','current <= amount'),('Stock.java','stock.put(sku,amount)','stock.put(sku,current+amount)'),('Stock.java','<= item.getValue()','< item.getValue()')]
    return files,defects


def spring_alerts():
    files={'Service.java': '''import java.util.*;
class Service {
    static Map<String,Object> solve(Map<String,Object> data) {
        var groups = Readings.group(Data.rows(data.get("readings")));
        var alerts = new ArrayList<Map<String,Object>>();
        groups.forEach((sensor,series) -> {
            var best = Streaks.longest(series,((Number)data.get("threshold")).doubleValue(),Data.number(data,"max_gap"));
            if (best != null && Data.number(best,"count") >= Data.number(data,"min_samples")) {
                best.put("sensor",sensor); alerts.add(best);
            }
        });
        return Map.of("alerts",alerts);
    }
}
''','Readings.java': '''import java.util.*;
class Readings {
    static Map<String,TreeMap<Integer,Double>> group(List<Map<String,Object>> readings) {
        var groups = new TreeMap<String,TreeMap<Integer,Double>>();
        for (var item : readings) {
            String sensor = Data.text(item,"sensor").strip().toUpperCase(Locale.ROOT);
            var samples = groups.computeIfAbsent(sensor,key -> new TreeMap<>());
            Number value = (Number)item.get("temp");
            samples.put(Data.number(item,"time"),value == null ? null : value.doubleValue());
        }
        return groups;
    }
}
''','Streaks.java': '''import java.util.*;
class Streaks {
    static Map<String,Object> longest(TreeMap<Integer,Double> series, double threshold, int maxGap) {
        Map<String,Object> best = null;
        Integer previous = null;
        int start = 0, count = 0;
        for (var reading : series.entrySet()) {
            int time = reading.getKey(); Double temp = reading.getValue();
            if (temp == null || temp < threshold) { previous = null; count = 0; continue; }
            if (previous == null || time - previous > maxGap) { start = time; count = 0; }
            previous = time; count++;
            if (best == null || count > Data.number(best,"count")) {
                best = new HashMap<>(Map.of("start",start,"end",time,"count",count));
            }
        }
        return best;
    }
}
'''}
    defects=[('Readings.java','Data.text(item,"sensor").strip().toUpperCase','Data.text(item,"sensor").toUpperCase'),('Readings.java','samples.put(Data.number(item,"time"),value == null ? null : value.doubleValue());','if (!samples.containsKey(Data.number(item,"time"))) samples.put(Data.number(item,"time"),value == null ? null : value.doubleValue());'),('Streaks.java','if (temp == null || temp < threshold)','if (temp == null) continue;\n            if (temp < threshold)'),('Streaks.java','temp < threshold','temp <= threshold'),('Streaks.java','time - previous > maxGap','time - previous >= maxGap'),('Streaks.java','count > Data.number(best,"count")','count >= Data.number(best,"count")')]
    return files,defects


def variants(project):
    index = ['debug-shopping-cart','debug-inventory-tracker','debug-temperature-alerts'].index(project['slug'])
    js, js_defects = [express_cart,express_inventory,express_alerts][index]()
    java, java_defects = [spring_cart,spring_inventory,spring_alerts][index]()
    js.update({'main.js':EXPRESS_MAIN,'README.md':'# Express (Node.js)\nPOST /evaluate accepts the shared JSON request. The judge executes the Express router in memory.\n'})
    java.update({'Main.java':SPRING_MAIN,'Data.java':JAVA_UTIL,'README.md':'# Spring Boot (Java 21)\nPOST /evaluate accepts the shared JSON request. The judge uses Spring MVC MockMvc to execute requests without a network listener.\n'})
    result={'FASTAPI':fastapi(project),
            'EXPRESS':variant(js,js_defects,'main.js',['main.js','README.md']),
            'SPRING_BOOT':variant(java,java_defects,'Main.java',['Main.java','Data.java','README.md'])}
    return {framework:structure(project,framework,implementation) for framework,implementation in result.items()}


CHALLENGES={
    'debug-shopping-cart': {
        'endpoint':'/api/checkout/quote',
        'background':'The checkout team calculates a quote before an order is placed. A recent pricing release introduced regressions in promotion eligibility, tax allocation and delivery charges. Finance has reported mismatches between quoted totals and the rules in the pricing specification.',
        'fields':'`items`: array of `{unit_cents, quantity, taxable}`. `coupon`: optional string. `customer`: optional customer type. `shipping`: optional delivery method (`standard` or `express`).',
        'response':'`subtotal`, `discount`, `taxable`, `tax`, `shipping`, `total` (all integer cents).',
        'reports':['Several bulk orders show inconsistent checkout quotes.','Finance notices tax discrepancies on mixed taxable and non-taxable baskets.','Support reports that some eligible promotions and delivery options produce unexpected totals.'],
        'tests':['Quote for a mixed taxable basket','Bulk purchase with a promotion'],
    },
    'debug-inventory-tracker': {
        'endpoint':'/api/inventory/reconcile',
        'background':'A warehouse sends a daily stock snapshot and events collected by handheld scanners. Scans can arrive late or be retransmitted during network outages. The ledger service must reconcile them before a replenishment report is sent to the purchasing team. Recent reports disagree with the physical stock count.',
        'fields':'`opening`: object mapping SKU names to quantities. `events`: array of `{id, sku, time, kind, quantity}`. `thresholds`: object mapping SKU names to reorder thresholds.',
        'response':'`stock`: final normalized stock map. `rejected`: event IDs in processing order. `reorder`: alphabetically sorted SKU names.',
        'reports':['The same stock import can give a different ledger when scanner records arrive late.','Inventory staff have noticed valid orders being rejected.','The purchasing report sometimes omits SKUs that need replenishment.'],
        'tests':['Ordinary receipt and shipment ledger','Shipment consuming the available stock'],
    },
    'debug-temperature-alerts': {
        'endpoint':'/api/sensors/alerts',
        'background':'Greenhouse controllers upload batches of temperature readings to an alert service. Operators depend on the alert report to identify sustained overheating. Devices occasionally retransmit corrected samples, and some readings are missing. The most recent service version produces inconsistent alerts for the same greenhouse conditions.',
        'fields':'`readings`: array of `{sensor, time, temp}`. `threshold`: minimum hot temperature. `min_samples`: minimum streak size. `max_gap`: maximum allowed time between samples.',
        'response':'`alerts`: array of objects containing `sensor`, `start`, `end`, and `count`.',
        'reports':['A sensor can appear under multiple names after uploads from different devices.','The alert report does not consistently reflect hot periods around threshold boundaries.','Operators see unexpected start and end times after sample corrections or outages.'],
        'tests':['Independent sensor alert calculation','Out-of-order readings at the threshold'],
    },
}


def challenge_statement(project):
    info=CHALLENGES[project['slug']]
    rules=project['statement'].split('## Rules\n',1)[1].split('\n## Input and output',1)[0].strip()
    reports='\n'.join('- '+report for report in info['reports'])
    sample_input,sample_output=project['public'][0]
    return f'''## {project['name']}
## Project background
{info['background']}

## API contract
`POST {info['endpoint']}` accepts a JSON request and returns HTTP 200 with a JSON response for valid inputs.

### Request
{info['fields']}

### Response
{info['response']}

## Expected behavior
{rules}

## Example request
```json
{json.dumps(json.loads(sample_input),indent=2)}
```

## Example response
```json
{json.dumps(json.loads(sample_output),indent=2)}
```

## Reported regressions
{reports}

## Repository layout
- Application and route/controller files expose the REST endpoint.
- Service modules implement validation, calculations and reporting.
- `tests/public_cases.json` contains the named visible cases and expected responses.
- `README.md` explains the contract. Build configuration and the judge entrypoint are read-only.

## Your task
Investigate the existing API and service modules, reproduce the failures using the public tests, and repair the implementation. Keep the response contract and project interfaces intact. The README and test fixtures are read-only.

The judge checks two public tests and ten hidden tests covering the documented requirements. Fix the underlying behavior and avoid hardcoding samples.'''


def structure(project,framework,implementation):
    """Give each project real framework-specific app, service and test folders."""
    info=CHALLENGES[project['slug']]
    endpoint=info['endpoint']
    def rearrange(source):
        result={}
        if framework=='FASTAPI':
            for name,content in source.items():
                if name.endswith('.py') and name!='main.py':
                    result['app/services/'+name]=re.sub(r'^from (\w+) import ',r'from .\1 import ',content,flags=re.M)
            result['app/__init__.py']=''
            result['app/services/__init__.py']=''
            result['app/api.py']=f'''from fastapi import FastAPI
from .services.service import solve

app = FastAPI()

@app.post('{endpoint}')
async def evaluate(payload: dict):
    return solve(payload)
'''
            start=FASTAPI_MAIN.index("if __name__ == '__main__':")
            result['main.py']=('import json\nfrom app.api import app\n\n'+FASTAPI_MAIN[start:]).replace('/evaluate',endpoint)
            result['requirements.txt']='fastapi\nuvicorn\n'
        elif framework=='EXPRESS':
            for name,content in source.items():
                if name.endswith('.js') and name!='main.js':result['src/services/'+name]=content
            result['src/routes/evaluation.js']=f'''const express = require('express');
const {{ solve }} = require('../services/service');

const router = express.Router();
router.post('{endpoint}', (req, res) => res.json(solve(req.body)));
module.exports = router;
'''
            result['src/app.js']='''const express = require('express');
const router = require('./routes/evaluation');
const app = express();
app.use(express.json());
app.use(router);
module.exports = app;
'''
            start=EXPRESS_MAIN.index('function canonical')
            result['main.js']=("const mocks = require('node-mocks-http');\nconst fs = require('node:fs');\nconst router = require('./src/routes/evaluation');\n\n"+EXPRESS_MAIN[start:]).replace('/evaluate',endpoint)
            result['package.json']=json.dumps({'name':project['slug'],'private':True,'scripts':{'test':'node tests/repository.test.js'},'dependencies':{'express':'4.21.2'},'devDependencies':{'node-mocks-http':'1.16.2'}},indent=2)+'\n'
        else:
            for name,content in source.items():
                if name.endswith('.java') and name!='Main.java':result['src/main/java/'+name]=content
            controller=SPRING_MAIN.index('@RestController\nclass EvaluationController')
            result['src/main/java/EvaluationController.java']=('import org.springframework.web.bind.annotation.*;\nimport java.util.Map;\n\n'+SPRING_MAIN[controller:]).replace('/evaluate',endpoint)
            runner=SPRING_MAIN[:controller].replace('/evaluate',endpoint)
            runner=runner.replace('@SpringBootConfiguration\n@EnableAutoConfiguration\n@Import(EvaluationController.class)\n','')
            runner=runner.replace('        if (args.length > 0 && args[0].equals("serve")) {\n            SpringApplication.run(Main.class, args);\n            return;\n        }\n','')
            result['Main.java']=runner
            result['src/main/java/Application.java']='''import org.springframework.boot.SpringApplication;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.Import;

@SpringBootConfiguration
@EnableAutoConfiguration
@Import(EvaluationController.class)
public class Application {
    public static void main(String[] args) { SpringApplication.run(Application.class,args); }
}
'''
            result['pom.xml']='''<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <parent><groupId>org.springframework.boot</groupId><artifactId>spring-boot-starter-parent</artifactId><version>3.5.16</version></parent>
  <groupId>org.onlinejudge.practice</groupId><artifactId>repository-api</artifactId><version>1.0</version>
  <properties><java.version>21</java.version></properties>
  <dependencies>
    <dependency><groupId>org.springframework.boot</groupId><artifactId>spring-boot-starter-web</artifactId></dependency>
    <dependency><groupId>org.springframework.boot</groupId><artifactId>spring-boot-starter-test</artifactId><scope>test</scope></dependency>
  </dependencies>
</project>
'''
        if framework=='FASTAPI':
            result['tests/test_repository.py']='''import json
from pathlib import Path
from app.services.service import solve

def test_public_cases():
    cases = json.loads((Path(__file__).parent / "public_cases.json").read_text())
    for case in cases:
        assert solve(case["request"]) == case["expected"], case["name"]
'''
        elif framework=='EXPRESS':
            result['tests/repository.test.js']='''const assert = require('node:assert/strict');
const fs = require('node:fs');
const mocks = require('node-mocks-http');
const router = require('../src/routes/evaluation');

const cases = JSON.parse(fs.readFileSync('tests/public_cases.json', 'utf8'));
for (const item of cases) {
    const request = mocks.createRequest({ method: item.method, url: item.path, body: item.request });
    const response = mocks.createResponse();
    router.handle(request, response, error => { if (error) throw error; });
    assert.equal(response.statusCode, 200, item.name);
    assert.deepEqual(response._getJSONData(), item.expected, item.name);
}
console.log(`Build checks passed (${cases.length})`);
'''
        else:
            result['src/test/java/RepositoryTests.java']='''import static org.junit.jupiter.api.Assertions.assertEquals;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class RepositoryTests {
    @Test
    void publicCasesPassThroughSpringMvc() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        JsonNode cases = mapper.readTree(Files.readString(Path.of("/work/tests/public_cases.json")));
        for (JsonNode item : cases) {
            PrintStream previousOut = System.out;
            PrintStream previousErr = System.err;
            var previousIn = System.in;
            var output = new ByteArrayOutputStream();
            try (var capturedOut = new PrintStream(output); var capturedErr = new PrintStream(new ByteArrayOutputStream())) {
                System.setOut(capturedOut);
                System.setErr(capturedErr);
                System.setIn(new ByteArrayInputStream(item.get("request").toString().getBytes(StandardCharsets.UTF_8)));
                Main.main(new String[0]);
            } finally {
                System.setOut(previousOut);
                System.setErr(previousErr);
                System.setIn(previousIn);
            }
            assertEquals(item.get("expected"), mapper.readTree(output.toString(StandardCharsets.UTF_8)), item.path("name").asText());
        }
    }
}
'''
        return result

    reference=rearrange(implementation['reference'])
    seeded=rearrange(implementation['files'])
    public_cases=[{'name':name,'method':'POST','path':endpoint,'request':json.loads(data),'expected':json.loads(expected)} for name,(data,expected) in zip(info['tests'],project['public'])]
    locked={implementation['entrypoint'],'README.md','tests/public_cases.json','tests/test_repository.py','tests/repository.test.js','src/test/java/RepositoryTests.java','requirements.txt','package.json','pom.xml','app/__init__.py','app/services/__init__.py','src/main/java/Data.java','src/main/java/Application.java'}
    editable=[name for name in reference if name not in locked]
    overview='\n'.join('  '+name for name in sorted(reference))
    readme=challenge_statement(project)+f'\n\n## Project files\n```text\n{overview}\n  README.md\n```\n\nUse Build to compile the project and run its read-only tests. Submit also evaluates the hidden assessment cases. The entrypoint is retained by the judge and supplies API requests without external network access.\n'
    for files in (reference,seeded):
        files['README.md']=readme
        files['tests/public_cases.json']=json.dumps(public_cases,indent=2)+'\n'
    return {'entrypoint':implementation['entrypoint'],'editablePaths':editable,'restrictedPaths':sorted(name for name in reference if name not in editable),'files':seeded,'reference':reference}

