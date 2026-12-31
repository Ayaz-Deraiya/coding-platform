"""Original, layered backend projects and their regression fixtures.

The three frameworks implement the same contract for each challenge. Only the
starter sources and public fixtures are published to contestants.
"""
import json
import re
from dataclasses import dataclass

from repository_framework_examples import FASTAPI_MAIN, EXPRESS_MAIN, SPRING_MAIN
from repository_practice_examples import mutate


def snake(name):
    return re.sub(r'(?<!^)(?=[A-Z])', '_', name).lower()


@dataclass(frozen=True)
class Scenario:
    slug: str
    title: str
    domain: str
    entity: str
    endpoint: str
    result_key: str
    value_key: str
    total_key: str
    fields: dict
    baseline: dict
    rules: str
    # Each tuple contains the correct expression and one realistic regression.
    python: tuple
    java: tuple
    javascript: tuple
    variants: tuple
    clock: bool = False


SCENARIOS = (
    Scenario('subscription-billing-preview', 'Subscription Billing Preview', 'billing', 'Subscription',
        '/api/v1/billing/preview', 'invoices', 'amountCents', 'totalCents',
        {'state':'str','seats':'int','unitPriceCents':'int','discountPercent':'int'},
        {'state':'ACTIVE','seats':3,'unitPriceCents':199,'discountPercent':15},
        'Only ACTIVE subscriptions with at least one seat are billable. Calculate each invoice in integer cents by multiplying seats by the unit price, applying the percentage discount to that entire subtotal, and rounding down once. Unit prices and seat counts range from 0 through 1,000,000; discounts range from 0 through 100.',
        (('record.state == "ACTIVE"','record.state != "CANCELLED"'),('record.seats > 0','record.seats >= 0'),
         ('record.seats * record.unit_price_cents * (100 - record.discount_percent) // 100','record.seats * (record.unit_price_cents * (100 - record.discount_percent) // 100)')),
        (('record.state().equals("ACTIVE")','!record.state().equals("CANCELLED")'),('record.seats() > 0','record.seats() >= 0'),
         ('record.seats() * record.unitPriceCents() * (100 - record.discountPercent()) / 100','record.seats() * (record.unitPriceCents() * (100 - record.discountPercent()) / 100)')),
        (("record.state === 'ACTIVE'","record.state !== 'CANCELLED'"),('record.seats > 0','record.seats >= 0'),
         ('Math.floor(record.seats * record.unitPriceCents * (100 - record.discountPercent) / 100)','record.seats * Math.floor(record.unitPriceCents * (100 - record.discountPercent) / 100)')),
        ({'state':'PAUSED'},{'seats':0},{'seats':2,'unitPriceCents':101,'discountPercent':33},{'state':'CANCELLED'},{'discountPercent':100},{'seats':7,'unitPriceCents':501,'discountPercent':19})),
    Scenario('fulfillment-shipping-quotes', 'Fulfillment Shipping Quotes', 'shipping', 'Shipment',
        '/api/v1/shipping/quotes', 'quotes', 'chargeCents', 'totalCents',
        {'zone':'str','weightGrams':'int','insuredValueCents':'int','express':'bool'},
        {'zone':'DOMESTIC','weightGrams':1501,'insuredValueCents':2250,'express':False},
        'Quote shipments for DOMESTIC and INTERNATIONAL zones with a positive weight of at most 20,000 grams. Express shipping is available only domestically. The base charge is 500 cents domestically or 1,200 internationally, plus 200 cents for each started kilogram, 300 cents for express, and 1 cent per 100 cents of insured value (rounded down). Input weight and insured value are nonnegative integers at most 100,000,000.',
        (('record.zone in ("DOMESTIC", "INTERNATIONAL")','record.zone != "UNKNOWN"'),('0 < record.weight_grams <= 20_000 and (not record.express or record.zone == "DOMESTIC")','0 < record.weight_grams < 20_000 and (not record.express or record.zone == "DOMESTIC")'),
         ('(500 if record.zone == "DOMESTIC" else 1200) + ((record.weight_grams + 999) // 1000) * 200 + (300 if record.express else 0) + record.insured_value_cents // 100','(500 if record.zone == "DOMESTIC" else 1200) + (record.weight_grams // 1000) * 200 + (300 if record.express else 0) + record.insured_value_cents // 100')),
        (('record.zone().equals("DOMESTIC") || record.zone().equals("INTERNATIONAL")','!record.zone().equals("UNKNOWN")'),('record.weightGrams() > 0 && record.weightGrams() <= 20_000 && (!record.express() || record.zone().equals("DOMESTIC"))','record.weightGrams() > 0 && record.weightGrams() < 20_000 && (!record.express() || record.zone().equals("DOMESTIC"))'),
         ('(record.zone().equals("DOMESTIC") ? 500 : 1200) + ((record.weightGrams() + 999) / 1000) * 200 + (record.express() ? 300 : 0) + record.insuredValueCents() / 100','(record.zone().equals("DOMESTIC") ? 500 : 1200) + (record.weightGrams() / 1000) * 200 + (record.express() ? 300 : 0) + record.insuredValueCents() / 100')),
        (("['DOMESTIC', 'INTERNATIONAL'].includes(record.zone)","record.zone !== 'UNKNOWN'"),('record.weightGrams > 0 && record.weightGrams <= 20000 && (!record.express || record.zone === "DOMESTIC")','record.weightGrams > 0 && record.weightGrams < 20000 && (!record.express || record.zone === "DOMESTIC")'),
         ('(record.zone === "DOMESTIC" ? 500 : 1200) + Math.ceil(record.weightGrams / 1000) * 200 + (record.express ? 300 : 0) + Math.floor(record.insuredValueCents / 100)','(record.zone === "DOMESTIC" ? 500 : 1200) + Math.floor(record.weightGrams / 1000) * 200 + (record.express ? 300 : 0) + Math.floor(record.insuredValueCents / 100)')),
        ({'zone':'REMOTE'},{'weightGrams':20000},{'weightGrams':1001},{'zone':'INTERNATIONAL','express':True},{'zone':'INTERNATIONAL','weightGrams':2000},{'express':True,'insuredValueCents':9999})),
    Scenario('webhook-retry-planner', 'Webhook Retry Planner', 'webhooks', 'Delivery',
        '/api/v1/webhooks/retries', 'deliveries', 'retryAt', 'scheduledCount',
        {'status':'str','eventType':'str','subscribedEvent':'str','attempts':'int','availableAt':'int'},
        {'status':'FAILED','eventType':'order.paid','subscribedEvent':'order.paid','attempts':2,'availableAt':900},
        'A delivery may be retried only when its status is FAILED, its event type exactly equals the subscription event, fewer than five attempts have been made, and availableAt is at or before now. Attempts range from 0 through 100. The retry timestamp is now plus 30 seconds multiplied by two to the power of attempts. Times are integer Unix seconds from 0 through 4,000,000,000; the summary is the number of scheduled deliveries.',
        (('record.status == "FAILED" and record.event_type == record.subscribed_event','record.status == "FAILED" or record.event_type == record.subscribed_event'),('record.attempts < 5 and record.available_at <= now','record.attempts <= 5 and record.available_at <= now'),
         ('now + 30 * (2 ** record.attempts)','now + 30 * (2 ** max(0, record.attempts - 1))')),
        (('record.status().equals("FAILED") && record.eventType().equals(record.subscribedEvent())','record.status().equals("FAILED") || record.eventType().equals(record.subscribedEvent())'),('record.attempts() < 5 && record.availableAt() <= now','record.attempts() <= 5 && record.availableAt() <= now'),
         ('now + 30 * (1L << record.attempts())','now + 30 * (1L << Math.max(0, record.attempts() - 1))')),
        (("record.status === 'FAILED' && record.eventType === record.subscribedEvent","record.status === 'FAILED' || record.eventType === record.subscribedEvent"),('record.attempts < 5 && record.availableAt <= now','record.attempts <= 5 && record.availableAt <= now'),
         ('now + 30 * 2 ** record.attempts','now + 30 * 2 ** Math.max(0, record.attempts - 1)')),
        ({'eventType':'order.cancelled'},{'attempts':5},{'attempts':3},{'availableAt':1001},{'status':'DELIVERED'},{'attempts':0,'availableAt':1000}),True),
)


def compact(value):
    return json.dumps(value, sort_keys=True, separators=(',', ':'))+'\n'


def fixture(scenario):
    def row(id='a', tenant='acme', **overrides):
        return {'id':id,'tenantId':tenant,**scenario.baseline,**overrides}
    def request(*records):
        return {'tenantId':'acme','records':list(records),**({'now':1000} if scenario.clock else {})}
    a,b,c,d,e,f=scenario.variants
    public=[request(row(),row('b',**a),row('c','acme-west')),request(row('a',**b),row('a'),row('b',**c),row('c',**f))]
    hidden=[request(row('a','acme-west')),request(row('a'),row('a',**a)),request(row('a',**a)),request(row('a',**b)),request(row('a',**c)),
            request(row('a',**d)),request(row('a',**e)),request(row('c',**f),row('b'),row('a','other')),request(),request(row('a','other'),row('a'),row('a',**f))]
    return public,hidden


def statement(s):
    field_list='\n'.join(f'- `{name}` — {kind.replace("str","string").replace("int","integer").replace("bool","boolean")}' for name,kind in s.fields.items())
    summary='Count the output rows.' if s.clock else f'Sum `{s.value_key}` across all output rows.'
    return f'''# {s.title}

## Incident report
Support has received inconsistent results from the {s.domain} API following a routine release. The team has reproduced several regressions in customer-specific batches. Diagnose the underlying issues across the data-access and business layers while preserving the existing HTTP contract.

## API contract
`POST {s.endpoint}` accepts an object containing `tenantId` (string), `records` (an ordered array){', and `now` (integer Unix seconds)' if s.clock else ''}. Every record contains `id`, `tenantId` and the following fields:

{field_list}

Only records belonging to the exact requested tenant may be processed. IDs are unique within a tenant; if a batch repeats an ID, retain its first occurrence, even if that occurrence is subsequently ineligible. Preserve the input order of retained records. Batches contain up to 1,000 records, identifiers are nonempty, and all string comparisons are case-sensitive.

{s.rules}

Return an object with `{s.result_key}` (an ordered array of eligible records, each containing `id` and `{s.value_key}`) and `{s.total_key}`. {summary} An empty result is an empty array and a zero summary. Inputs follow the declared types and numeric bounds.

## Work item
Five regressions are present. Inspect the request handler, in-memory data-access implementation and domain rules. Public regression tests are supplied; hidden tests exercise tenant boundaries, repeated IDs, eligibility and numerical edge cases. Keep the API contract and test harness intact.
'''


def python_sources(s):
    entity=s.entity; name=s.domain
    field_lines='\n'.join(f'    {snake(key)}: {kind}'+(f' = Field(alias="{key}")' if snake(key)!=key else '') for key,kind in s.fields.items())
    expr=s.python
    repo=f'app/repositories/{name}_repository.py'; policy=f'app/domain/{name}_policy.py'; calculator=f'app/domain/{name}_calculator.py'; service=f'app/services/{name}_service.py'
    clock='request.now' if s.clock else '0'
    total='len(results)' if s.clock else f'sum(item["{s.value_key}"] for item in results)'
    files={
        'app/schemas.py':f'''from pydantic import BaseModel, Field


class {entity}(BaseModel):
    id: str
    tenant_id: str = Field(alias="tenantId")
{field_lines}


class BatchRequest(BaseModel):
    tenant_id: str = Field(alias="tenantId")
    records: list[{entity}]
{('    now: int'+chr(10)) if s.clock else ''}''',
        repo:f'''from app.schemas import {entity}


class {entity}Repository:
    def for_tenant(self, records: list[{entity}], tenant_id: str) -> list[{entity}]:
        by_id: dict[str, {entity}] = {{}}
        for record in records:
            if record.tenant_id != tenant_id:
                continue
            by_id.setdefault(record.id, record)
        return list(by_id.values())
''',
        policy:f'''from app.schemas import {entity}


class {entity}Policy:
    def is_eligible(self, record: {entity}, now: int) -> bool:
        state_allowed = {expr[0][0]}
        within_limits = {expr[1][0]}
        return state_allowed and within_limits
''',
        calculator:f'''from app.schemas import {entity}


class {entity}Calculator:
    def calculate(self, record: {entity}, now: int) -> int:
        return {expr[2][0]}
''',
        service:f'''from app.schemas import BatchRequest
from app.repositories.{name}_repository import {entity}Repository
from app.domain.{name}_policy import {entity}Policy
from app.domain.{name}_calculator import {entity}Calculator


class {entity}Service:
    def __init__(self, repository: {entity}Repository, policy: {entity}Policy, calculator: {entity}Calculator):
        self.repository = repository
        self.policy = policy
        self.calculator = calculator

    def preview(self, request: BatchRequest) -> dict:
        records = self.repository.for_tenant(request.records, request.tenant_id)
        results = [{{"id": record.id, "{s.value_key}": self.calculator.calculate(record, {clock})}}
                   for record in records if self.policy.is_eligible(record, {clock})]
        return {{"{s.result_key}": results, "{s.total_key}": {total}}}


def get_service() -> {entity}Service:
    return {entity}Service({entity}Repository(), {entity}Policy(), {entity}Calculator())
''',
        'app/api/routes.py':f'''from fastapi import APIRouter, Depends
from app.schemas import BatchRequest
from app.services.{name}_service import {entity}Service, get_service

router = APIRouter()


@router.post("{s.endpoint}")
def preview(request: BatchRequest, service: {entity}Service = Depends(get_service)):
    return service.preview(request)
''',
        'app/main.py':f'''from fastapi import FastAPI
from app.api.routes import router

app = FastAPI(title="{s.title}")
app.include_router(router)
''',
        'main.py':('import json\nfrom app.main import app\n\n'+FASTAPI_MAIN[FASTAPI_MAIN.index("if __name__ == '__main__':"):]).replace('/evaluate',s.endpoint),
        'requirements.txt':'fastapi\nuvicorn\npytest\n',
        'tests/test_repository.py':f'''import json
from pathlib import Path
from app.schemas import BatchRequest
from app.services.{name}_service import get_service


def test_public_cases():
    cases = json.loads((Path(__file__).parent / "public_cases.json").read_text())
    for case in cases:
        assert get_service().preview(BatchRequest(**case["request"])) == case["expected"], case["name"]
''',
    }
    # The judge's FastAPI ASGI transport is single-threaded. An async route and
    # dependency keep computation on the same event-loop thread.
    files['app/api/routes.py']=files['app/api/routes.py'].replace('def preview(', 'async def preview(').replace('Depends(get_service)', 'Depends(provide_service)').replace('router = APIRouter()','router = APIRouter()\n\n\nasync def provide_service():\n    return get_service()')
    for directory in ('app','app/api','app/services','app/domain','app/repositories'):
        files[directory+'/__init__.py']=''
    defects=[(repo,'record.tenant_id != tenant_id','not record.tenant_id.startswith(tenant_id)'),(repo,'by_id.setdefault(record.id, record)','by_id[record.id] = record'),(policy,*expr[0]),(policy,*expr[1]),(calculator,*expr[2])]
    return files, defects, [repo,policy,calculator,service,'app/api/routes.py']


def java_sources(s):
    name=s.domain; entity=s.entity; package=f'com.onlinejudge.{name}'; base='src/main/java/'+package.replace('.','/')+'/'
    types={'str':'String','int':'long','bool':'boolean'}
    properties=', '.join(f'{types[kind]} {key}' for key,kind in s.fields.items())
    repo=base+f'repository/{entity}Repository.java'; policy=base+f'domain/{entity}Policy.java'; calc=base+f'domain/{entity}Calculator.java'; service=base+f'service/{entity}Service.java'; controller=base+f'api/{entity}Controller.java'; expr=s.java
    clock='request.now()' if s.clock else '0'
    summary='results.size()' if s.clock else f'results.stream().mapToLong(item -> (Long) item.get("{s.value_key}")).sum()'
    files={
        base+f'model/{entity}.java':f'package {package}.model;\n\npublic record {entity}(String id, String tenantId, {properties}) {{}}\n',
        base+'model/BatchRequest.java':f'package {package}.model;\n\nimport java.util.List;\n\npublic record BatchRequest(String tenantId, List<{entity}> records'+(', long now' if s.clock else '')+') {}\n',
        repo:f'''package {package}.repository;

import {package}.model.{entity};
import org.springframework.stereotype.Repository;
import java.util.LinkedHashMap;
import java.util.List;

@Repository
public class {entity}Repository {{
    public List<{entity}> forTenant(List<{entity}> records, String tenantId) {{
        var byId = new LinkedHashMap<String, {entity}>();
        for (var record : records) {{
            if (!record.tenantId().equals(tenantId)) continue;
            byId.putIfAbsent(record.id(), record);
        }}
        return List.copyOf(byId.values());
    }}
}}
''',
        policy:f'''package {package}.domain;

import {package}.model.{entity};
import org.springframework.stereotype.Component;

@Component
public class {entity}Policy {{
    public boolean isEligible({entity} record, long now) {{
        boolean stateAllowed = {expr[0][0]};
        boolean withinLimits = {expr[1][0]};
        return stateAllowed && withinLimits;
    }}
}}
''',
        calc:f'''package {package}.domain;

import {package}.model.{entity};
import org.springframework.stereotype.Component;

@Component
public class {entity}Calculator {{
    public long calculate({entity} record, long now) {{
        return {expr[2][0]};
    }}
}}
''',
        service:f'''package {package}.service;

import {package}.model.BatchRequest;
import {package}.repository.{entity}Repository;
import {package}.domain.{entity}Policy;
import {package}.domain.{entity}Calculator;
import org.springframework.stereotype.Service;
import java.util.ArrayList;
import java.util.Map;

@Service
public class {entity}Service {{
    private final {entity}Repository repository;
    private final {entity}Policy policy;
    private final {entity}Calculator calculator;

    public {entity}Service({entity}Repository repository, {entity}Policy policy, {entity}Calculator calculator) {{
        this.repository = repository;
        this.policy = policy;
        this.calculator = calculator;
    }}

    public Map<String, Object> preview(BatchRequest request) {{
        var results = new ArrayList<Map<String, Object>>();
        for (var record : repository.forTenant(request.records(), request.tenantId())) {{
            if (policy.isEligible(record, {clock})) {{
                results.add(Map.of("id", record.id(), "{s.value_key}", calculator.calculate(record, {clock})));
            }}
        }}
        return Map.of("{s.result_key}", results, "{s.total_key}", {summary});
    }}
}}
''',
        controller:f'''package {package}.api;

import {package}.model.BatchRequest;
import {package}.service.{entity}Service;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import java.util.Map;

@RestController
public class {entity}Controller {{
    private final {entity}Service service;

    public {entity}Controller({entity}Service service) {{
        this.service = service;
    }}

    @PostMapping("{s.endpoint}")
    public Map<String, Object> preview(@RequestBody BatchRequest request) {{
        return service.preview(request);
    }}
}}
''',
        base+'Application.java':f'''package {package};

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class Application {{
    public static void main(String[] args) {{ SpringApplication.run(Application.class, args); }}
}}
''',
        'pom.xml':f'''<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <parent><groupId>org.springframework.boot</groupId><artifactId>spring-boot-starter-parent</artifactId><version>3.5.16</version></parent>
  <groupId>com.onlinejudge</groupId><artifactId>{s.slug}</artifactId><version>1.0.0</version>
  <properties><java.version>21</java.version></properties>
  <dependencies>
    <dependency><groupId>org.springframework.boot</groupId><artifactId>spring-boot-starter-web</artifactId></dependency>
    <dependency><groupId>org.springframework.boot</groupId><artifactId>spring-boot-starter-test</artifactId><scope>test</scope></dependency>
  </dependencies>
  <build><plugins><plugin><groupId>org.springframework.boot</groupId><artifactId>spring-boot-maven-plugin</artifactId><configuration><mainClass>{package}.Application</mainClass></configuration></plugin></plugins></build>
</project>
''',
        'src/test/java/RepositoryTests.java':'''import static org.junit.jupiter.api.Assertions.assertEquals;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.*;
import java.nio.file.*;
import org.junit.jupiter.api.Test;

class RepositoryTests {
    @Test void publicCases() throws Exception {
        var mapper = new ObjectMapper();
        var cases = mapper.readTree(Files.readString(Path.of("tests/public_cases.json")));
        for (JsonNode item : cases) {
            var previousIn = System.in;
            var previousOut = System.out;
            var previousErr = System.err;
            var output = new ByteArrayOutputStream();
            try (var captured = new PrintStream(output)) {
                System.setIn(new ByteArrayInputStream(item.get("request").toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
                System.setOut(captured);
                Main.main(new String[0]);
            } finally {
                System.setIn(previousIn);
                System.setOut(previousOut);
                System.setErr(previousErr);
            }
            assertEquals(item.get("expected"), mapper.readTree(output.toString(java.nio.charset.StandardCharsets.UTF_8)), item.path("name").asText());
        }
    }
}
''',
    }
    runner=SPRING_MAIN[:SPRING_MAIN.index('@RestController\nclass EvaluationController')]
    runner=runner.replace('@SpringBootConfiguration\n@EnableAutoConfiguration\n@Import(EvaluationController.class)\n','').replace('        if (args.length > 0 && args[0].equals("serve")) {\n            SpringApplication.run(Main.class, args);\n            return;\n        }\n','')
    runner=runner.replace('new EvaluationController()',f'new {entity}Controller(new {entity}Service(new {entity}Repository(), new {entity}Policy(), new {entity}Calculator()))').replace('/evaluate',s.endpoint)
    files['Main.java']=f'import {package}.api.{entity}Controller;\nimport {package}.service.{entity}Service;\nimport {package}.repository.{entity}Repository;\nimport {package}.domain.*;\n'+runner
    defects=[(repo,'!record.tenantId().equals(tenantId)','!record.tenantId().startsWith(tenantId)'),(repo,'byId.putIfAbsent(record.id(), record)','byId.put(record.id(), record)'),(policy,*expr[0]),(policy,*expr[1]),(calc,*expr[2])]
    return files,defects,[repo,policy,calc,service,controller]


def javascript_sources(s):
    entity=s.entity; name=s.domain; expr=s.javascript; repo=f'src/repositories/{name}.repository.js'; policy=f'src/domain/{name}.policy.js'; calc=f'src/domain/{name}.calculator.js'; service=f'src/services/{name}.service.js'; controller=f'src/controllers/{name}.controller.js'; route=f'src/routes/{name}.route.js'
    clock='request.now' if s.clock else '0'; total='results.length' if s.clock else f'results.reduce((sum, item) => sum + item.{s.value_key}, 0)'
    files={
        repo:f'''class {entity}Repository {{
  forTenant(records, tenantId) {{
    const byId = new Map();
    for (const record of records) {{
      if (record.tenantId !== tenantId) continue;
      if (!byId.has(record.id)) byId.set(record.id, record);
    }}
    return [...byId.values()];
  }}
}}

module.exports = {entity}Repository;
''',
        policy:f'''class {entity}Policy {{
  isEligible(record, now) {{
    const stateAllowed = {expr[0][0]};
    const withinLimits = {expr[1][0]};
    return stateAllowed && withinLimits;
  }}
}}

module.exports = {entity}Policy;
''',
        calc:f'''class {entity}Calculator {{
  calculate(record, now) {{
    return {expr[2][0]};
  }}
}}

module.exports = {entity}Calculator;
''',
        service:f'''class {entity}Service {{
  constructor(repository, policy, calculator) {{
    this.repository = repository;
    this.policy = policy;
    this.calculator = calculator;
  }}

  preview(request) {{
    const records = this.repository.forTenant(request.records, request.tenantId);
    const results = records.filter(record => this.policy.isEligible(record, {clock}))
      .map(record => ({{ id: record.id, {s.value_key}: this.calculator.calculate(record, {clock}) }}));
    return {{ {s.result_key}: results, {s.total_key}: {total} }};
  }}
}}

module.exports = {entity}Service;
''',
        controller:f'''class {entity}Controller {{
  constructor(service) {{
    this.service = service;
  }}

  preview(req, res, next) {{
    try {{
      res.json(this.service.preview(req.body));
    }} catch (error) {{
      next(error);
    }}
  }}
}}

module.exports = {entity}Controller;
''',
        route:f'''const express = require('express');
const {entity}Repository = require('../repositories/{name}.repository');
const {entity}Policy = require('../domain/{name}.policy');
const {entity}Calculator = require('../domain/{name}.calculator');
const {entity}Service = require('../services/{name}.service');
const {entity}Controller = require('../controllers/{name}.controller');

const router = express.Router();
const service = new {entity}Service(new {entity}Repository(), new {entity}Policy(), new {entity}Calculator());
const controller = new {entity}Controller(service);
router.post('{s.endpoint}', controller.preview.bind(controller));
module.exports = router;
''',
        'src/app.js':f'''const express = require('express');
const router = require('./routes/{name}.route');
const app = express();
app.use(express.json());
app.use(router);
app.use((error, req, res, next) => res.status(500).json({{ message: 'Request processing failed' }}));
module.exports = app;
''',
        'src/server.js':"const app = require('./app');\napp.listen(Number(process.env.PORT || 3000));\n",
        'package.json':json.dumps({'name':s.slug,'private':True,'scripts':{'start':'node src/server.js','test':'node tests/repository.test.js'},'dependencies':{'express':'4.21.2'},'devDependencies':{'node-mocks-http':'1.16.2'}},indent=2)+'\n',
        'main.js':(f"const mocks = require('node-mocks-http');\nconst fs = require('node:fs');\nconst router = require('./{route[:-3]}');\n\n"+EXPRESS_MAIN[EXPRESS_MAIN.index('function canonical'):]).replace('/evaluate',s.endpoint),
        'tests/repository.test.js':f'''const assert = require('node:assert/strict');
const fs = require('node:fs');
const mocks = require('node-mocks-http');
const router = require('../{route[:-3]}');

const cases = JSON.parse(fs.readFileSync('tests/public_cases.json', 'utf8'));
for (const item of cases) {{
  const req = mocks.createRequest({{ method: 'POST', url: item.path, body: item.request }});
  const res = mocks.createResponse();
  router.handle(req, res, error => {{ if (error) throw error; }});
  assert.equal(res.statusCode, 200, item.name);
  assert.deepEqual(res._getJSONData(), item.expected, item.name);
}}
''',
    }
    defects=[(repo,'record.tenantId !== tenantId','!record.tenantId.startsWith(tenantId)'),(repo,'if (!byId.has(record.id)) byId.set(record.id, record)','byId.set(record.id, record)'),(policy,*expr[0]),(policy,*expr[1]),(calc,*expr[2])]
    return files,defects,[repo,policy,calc,service,controller,route]


def expected(s, request):
    """Independent fixture oracle; intentionally does not import application modules."""
    seen=set(); results=[]
    for r in request['records']:
        if r['tenantId']!=request['tenantId'] or r['id'] in seen:continue
        seen.add(r['id'])
        if s.domain=='billing':
            if r['state']!='ACTIVE' or r['seats']<1:continue
            value=r['seats']*r['unitPriceCents']*(100-r['discountPercent'])//100
        elif s.domain=='shipping':
            if r['zone'] not in ('DOMESTIC','INTERNATIONAL') or not 1<=r['weightGrams']<=20000 or r['express'] and r['zone']!='DOMESTIC':continue
            value=(500 if r['zone']=='DOMESTIC' else 1200)+((r['weightGrams']+999)//1000)*200+300*int(r['express'])+r['insuredValueCents']//100
        else:
            if r['status']!='FAILED' or r['eventType']!=r['subscribedEvent'] or r['attempts']>=5 or r['availableAt']>request['now']:continue
            value=request['now']+30*2**r['attempts']
        results.append({'id':r['id'],s.value_key:value})
    return {s.result_key:results,s.total_key:len(results) if s.clock else sum(r[s.value_key] for r in results)}


def variants(s):
    public,_=fixture(s)
    cases=[{'name':f'Public regression {i+1}','method':'POST','path':s.endpoint,'request':r,'expected':expected(s,r)} for i,r in enumerate(public)]
    variants={}
    for framework,builder,entry in (('FASTAPI',python_sources,'main.py'),('SPRING_BOOT',java_sources,'Main.java'),('EXPRESS',javascript_sources,'main.js')):
        reference,defects,editable=builder(s)
        reference['tests/public_cases.json']=json.dumps(cases,indent=2)+'\n'
        overview='\n'.join(sorted(reference))
        reference['README.md']=statement(s)+'\n## Repository structure\n```text\n'+overview+'\n```\n\nRun Build to execute the read-only public regression tests. Submit evaluates hidden cases. The judge uses in-memory records to isolate the business rules and requires no external database or network.\n'
        variants[framework]={'entrypoint':entry,'editablePaths':editable,'restrictedPaths':sorted(set(reference)-set(editable)),'reference':reference,'files':mutate(reference,defects),'defects':defects}
    return variants


def exercises():
    for s in SCENARIOS:
        public,hidden=fixture(s)
        yield s,{'slug':s.slug,'name':s.title,'statement':statement(s),'difficulty':'MEDIUM','minutes':60,'bug_count':5,
                 'public':[(compact(r),compact(expected(s,r))) for r in public], 'hidden':[(compact(r),compact(expected(s,r))) for r in hidden], 'variants':variants(s)}
