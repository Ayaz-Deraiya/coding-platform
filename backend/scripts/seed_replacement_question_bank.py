import json
import math
import os
import random
import urllib.error
import urllib.request


API = os.environ.get("JUDGE_API_URL", "http://localhost:8080/api/v1").rstrip("/")
EMAIL = os.environ["JUDGE_ADMIN_EMAIL"]
PASSWORD = os.environ["JUDGE_ADMIN_PASSWORD"]


def request(path, payload=None, token=None):
    body = None if payload is None else json.dumps(payload).encode()
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    req = urllib.request.Request(API + path, data=body, headers=headers, method="POST")
    try:
        with urllib.request.urlopen(req, timeout=30) as response:
            content = response.read()
            return json.loads(content) if content else None
    except urllib.error.HTTPError as error:
        detail = error.read().decode("utf-8", errors="replace")
        raise RuntimeError(f"{path}: HTTP {error.code}: {detail}") from error


def make_case(input_text, answer):
    return {"input": input_text.rstrip("\n") + "\n", "expected": str(answer) + "\n"}


def problem(slug, title, statement, difficulty, sample_input, sample_output, generator):
    return {
        "slug": slug,
        "title": title,
        "statement": statement,
        "difficulty": difficulty,
        "sample_input": sample_input,
        "sample_output": sample_output,
        "generator": generator,
    }


def maximum_subarray_cases():
    rng = random.Random(1401)
    cases = [make_case("9\n-2 1 -3 4 -1 2 1 -5 4", 6)]
    for _ in range(49):
        values = [rng.randint(-1000, 1000) for _ in range(rng.randint(1, 80))]
        best = current = values[0]
        for value in values[1:]:
            current = max(value, current + value)
            best = max(best, current)
        cases.append(make_case(f"{len(values)}\n{' '.join(map(str, values))}", best))
    return cases


def binary_search_cases():
    rng = random.Random(1402)
    cases = [make_case("8 4\n1 2 4 4 4 6 7 9", 2)]
    for _ in range(49):
        values = sorted(rng.randint(-1000, 1000) for _ in range(rng.randint(1, 100)))
        target = rng.choice(values) if rng.random() < 0.7 else rng.randint(-1100, 1100)
        answer = next((index for index, value in enumerate(values) if value == target), -1)
        cases.append(make_case(f"{len(values)} {target}\n{' '.join(map(str, values))}", answer))
    return cases


def two_sum_cases():
    rng = random.Random(1403)
    cases = [make_case("5 6\n1 5 7 -1 5", 3)]
    for _ in range(49):
        values = [rng.randint(-30, 30) for _ in range(rng.randint(1, 40))]
        target = rng.randint(-40, 40)
        answer = sum(values[left] + values[right] == target
                     for left in range(len(values)) for right in range(left + 1, len(values)))
        cases.append(make_case(f"{len(values)} {target}\n{' '.join(map(str, values))}", answer))
    return cases


def balanced_brackets_cases():
    rng = random.Random(1404)
    pairs = {"(": ")", "[": "]", "{": "}"}

    def valid(text):
        stack = []
        for character in text:
            if character in pairs:
                stack.append(pairs[character])
            elif not stack or stack.pop() != character:
                return False
        return not stack

    cases = [make_case("({[]})", "YES"), make_case("([)]", "NO")]
    alphabet = "()[]{}"
    for _ in range(48):
        text = "".join(rng.choice(alphabet) for _ in range(rng.randint(1, 80)))
        cases.append(make_case(text, "YES" if valid(text) else "NO"))
    return cases


def diagonal_difference_cases():
    rng = random.Random(1405)
    cases = [make_case("3\n1 2 3\n4 5 6\n9 8 9", 2)]
    for _ in range(49):
        size = rng.randint(1, 20)
        matrix = [[rng.randint(-1000, 1000) for _ in range(size)] for _ in range(size)]
        answer = abs(sum(matrix[i][i] for i in range(size))
                     - sum(matrix[i][size - 1 - i] for i in range(size)))
        text = str(size) + "\n" + "\n".join(" ".join(map(str, row)) for row in matrix)
        cases.append(make_case(text, answer))
    return cases


def rotate_array_cases():
    rng = random.Random(1406)
    cases = [make_case("5 2\n1 2 3 4 5", "4 5 1 2 3")]
    for _ in range(49):
        values = [rng.randint(-10000, 10000) for _ in range(rng.randint(1, 100))]
        shift = rng.randint(0, 10**9)
        amount = shift % len(values)
        rotated = values[-amount:] + values[:-amount] if amount else values
        cases.append(make_case(f"{len(values)} {shift}\n{' '.join(map(str, values))}",
                               " ".join(map(str, rotated))))
    return cases


def unique_substring_cases():
    rng = random.Random(1407)
    cases = [make_case("abcabcbb", 3), make_case("bbbbb", 1)]

    def longest(text):
        last = {}
        start = best = 0
        for index, character in enumerate(text):
            if character in last and last[character] >= start:
                start = last[character] + 1
            last[character] = index
            best = max(best, index - start + 1)
        return best

    for _ in range(48):
        text = "".join(rng.choice("abcdefghijklmnopqrstuvwxyz") for _ in range(rng.randint(1, 160)))
        cases.append(make_case(text, longest(text)))
    return cases


def merge_interval_cases():
    rng = random.Random(1408)
    cases = [make_case("4\n1 3\n2 6\n8 10\n15 18", 3)]
    for _ in range(49):
        intervals = []
        for _ in range(rng.randint(1, 40)):
            start = rng.randint(-1000, 1000)
            intervals.append((start, start + rng.randint(0, 100)))
        intervals.sort()
        merged = []
        for start, end in intervals:
            if not merged or start > merged[-1][1]:
                merged.append([start, end])
            else:
                merged[-1][1] = max(merged[-1][1], end)
        text = str(len(intervals)) + "\n" + "\n".join(f"{a} {b}" for a, b in intervals)
        cases.append(make_case(text, len(merged)))
    return cases


def gcd_lcm_cases():
    rng = random.Random(1409)
    cases = [make_case("12 18", "6 36"), make_case("0 7", "7 0")]
    for _ in range(48):
        left = rng.randint(0, 10**12)
        right = rng.randint(0, 10**12)
        divisor = math.gcd(left, right)
        multiple = 0 if divisor == 0 else left // divisor * right
        cases.append(make_case(f"{left} {right}", f"{divisor} {multiple}"))
    return cases


def frequency_query_cases():
    rng = random.Random(1410)
    cases = [make_case("7 4\n1 2 2 3 1 2 4\n2 1 5 4", "3\n2\n0\n1")]
    for _ in range(49):
        values = [rng.randint(-100, 100) for _ in range(rng.randint(1, 100))]
        targets = [rng.randint(-110, 110) for _ in range(rng.randint(1, 30))]
        answers = [values.count(target) for target in targets]
        text = f"{len(values)} {len(targets)}\n{' '.join(map(str, values))}\n{' '.join(map(str, targets))}"
        cases.append(make_case(text, "\n".join(map(str, answers))))
    return cases


CODING_PROBLEMS = [
    problem("array-maximum-subarray", "Maximum Subarray Sum", """## Problem
Given an array of integers, find the largest sum of any non-empty contiguous subarray.

## Input
The first line contains `n`. The second line contains `n` integers.

## Output
Print the maximum contiguous-subarray sum.

## Examples
### Example 1
Input: `9
-2 1 -3 4 -1 2 1 -5 4`
Output: `6`

## Constraints
`1 ≤ n ≤ 100000`; each array value is between `-10^9` and `10^9`.""",
            "MEDIUM", "9\n-2 1 -3 4 -1 2 1 -5 4", "6", maximum_subarray_cases),
    problem("binary-search-first", "First Occurrence in Sorted Array", """## Problem
Given a sorted array and a target value, return the zero-based index of its first occurrence. Print `-1` if it is absent.

## Input
The first line contains `n` and target `x`. The second line contains `n` sorted integers.

## Output
Print the zero-based index of the first occurrence, or `-1`.

## Examples
### Example 1
Input: `8 4
1 2 4 4 4 6 7 9`
Output: `2`

## Constraints
`1 ≤ n ≤ 100000`; values and target are between `-10^9` and `10^9`.""",
            "EASY", "8 4\n1 2 4 4 4 6 7 9", "2", binary_search_cases),
    problem("two-sum", "Count Pairs with Target Sum", """## Problem
Given an array and a target `k`, count index pairs `(i, j)` such that `i < j` and `a[i] + a[j] = k`. Equal values at different indices form distinct pairs.

## Input
The first line contains `n` and `k`. The second line contains `n` integers.

## Output
Print the number of valid pairs.

## Examples
### Example 1
Input: `5 6
1 5 7 -1 5`
Output: `3`

## Constraints
`1 ≤ n ≤ 200000`; each value and `k` are between `-10^9` and `10^9`.""",
            "MEDIUM", "5 6\n1 5 7 -1 5", "3", two_sum_cases),
    problem("balanced-brackets", "Balanced Brackets", """## Problem
For each input string containing only `()`, `[]`, and `{}`, determine whether every opening bracket is closed in the correct order.

## Input
A single non-empty string of brackets.

## Output
Print `YES` if the brackets are balanced, otherwise print `NO`.

## Examples
### Example 1
Input: `({[]})`
Output: `YES`

### Example 2
Input: `([)]`
Output: `NO`

## Constraints
The string length is at most `200000`.""",
            "EASY", "({[]})", "YES", balanced_brackets_cases),
    problem("matrix-diagonal-difference", "Matrix Diagonal Difference", """## Problem
Given an `n × n` matrix, print the absolute difference between the sum of its main diagonal and the sum of its opposite diagonal.

## Input
The first line contains `n`, followed by `n` rows of `n` integers.

## Output
Print one non-negative integer: the absolute diagonal-sum difference.

## Examples
### Example 1
Input: `3
1 2 3
4 5 6
9 8 9`
Output: `2`

## Constraints
`1 ≤ n ≤ 1000`; matrix values are between `-10^6` and `10^6`.""",
            "EASY", "3\n1 2 3\n4 5 6\n9 8 9", "2", diagonal_difference_cases),
    problem("rotate-array-right", "Rotate Array Right", """## Problem
Rotate an array to the right by `k` positions. `k` may be larger than the array length.

## Input
The first line contains `n` and `k`. The second line contains `n` integers.

## Output
Print the rotated values in one space-separated line.

## Examples
### Example 1
Input: `5 2
1 2 3 4 5`
Output: `4 5 1 2 3`

## Constraints
`1 ≤ n ≤ 200000`; `0 ≤ k ≤ 10^18`; values are between `-10^9` and `10^9`.""",
            "EASY", "5 2\n1 2 3 4 5", "4 5 1 2 3", rotate_array_cases),
    problem("longest-unique-substring", "Longest Unique-Character Substring", """## Problem
Given a lowercase string, find the length of its longest substring containing no repeated character.

## Input
A non-empty lowercase English string.

## Output
Print the maximum length.

## Examples
### Example 1
Input: `abcabcbb`
Output: `3`

## Constraints
The string length is at most `200000`.""",
            "MEDIUM", "abcabcbb", "3", unique_substring_cases),
    problem("merge-intervals", "Count Merged Intervals", """## Problem
Merge all overlapping intervals, including intervals that share an endpoint, and print how many disjoint intervals remain.

## Input
The first line contains `n`. Each of the next `n` lines contains an interval start and end.

## Output
Print the number of intervals after merging.

## Examples
### Example 1
Input: `4
1 3
2 6
8 10
15 18`
Output: `3`

## Constraints
`1 ≤ n ≤ 200000`; each interval has `start ≤ end`.""",
            "MEDIUM", "4\n1 3\n2 6\n8 10\n15 18", "3", merge_interval_cases),
    problem("gcd-and-lcm", "GCD and LCM", """## Problem
Given two non-negative integers, print their greatest common divisor and least common multiple. Define the LCM as zero if either input is zero.

## Input
Two non-negative integers `a` and `b`.

## Output
Print `gcd(a,b)` and `lcm(a,b)` separated by a space.

## Examples
### Example 1
Input: `12 18`
Output: `6 36`

## Constraints
`0 ≤ a, b ≤ 10^12`.""",
            "EASY", "12 18", "6 36", gcd_lcm_cases),
    problem("frequency-queries", "Frequency Queries", """## Problem
Given an integer array and several query values, print how many times each query value appears.

## Input
The first line contains `n` and `q`. The second line contains `n` array values. The third line contains `q` query values.

## Output
Print one frequency per query, in query order.

## Examples
### Example 1
Input: `7 4
1 2 2 3 1 2 4
2 1 5 4`
Output: `3
2
0
1`

## Constraints
`1 ≤ n, q ≤ 200000`; values are between `-10^9` and `10^9`.""",
            "EASY", "7 4\n1 2 2 3 1 2 4\n2 1 5 4", "3\n2\n0\n1", frequency_query_cases),
]


MCQ_BANK = {
    "APTITUDE": [
        ("work-rate", "A can finish a task in 6 days and B in 3 days. How long do they take working together at constant rates?", "2 days", ["3 days", "4 days", "9 days"]),
        ("discount", "An item priced at 800 is discounted by 15%. What is its sale price?", "680", ["685", "700", "720"]),
        ("ratio", "The ratio of two numbers is 3:5 and their sum is 64. What is the smaller number?", "24", ["16", "32", "40"]),
        ("speed", "A 150 m train passes a pole in 10 seconds. What is its speed in km/h?", "54 km/h", ["15 km/h", "45 km/h", "60 km/h"]),
    ],
    "OOPS": [
        ("encapsulation", "Which OOP concept bundles state with methods and controls access to that state?", "Encapsulation", ["Inheritance", "Overloading", "Compilation"]),
        ("polymorphism", "A subclass overrides a virtual method and the call is selected using the object's runtime type. What is this?", "Runtime polymorphism", ["Lexical scoping", "Static linking", "Encapsulation"]),
        ("composition", "When should composition generally be preferred over inheritance?", "When one object uses another as a replaceable part", ["Whenever two classes share a name", "To make every field public", "Only to prevent object creation"]),
        ("interface", "What is the main purpose of an interface in object-oriented design?", "Define a contract that multiple implementations can satisfy", ["Store one global object", "Allocate memory manually", "Replace all data types"]),
    ],
    "CN": [
        ("tcp", "Which transport protocol provides ordered, reliable byte-stream delivery?", "TCP", ["UDP", "IP", "ARP"]),
        ("dns", "What does DNS primarily map for common web access?", "Domain names to IP addresses", ["MAC addresses to ports", "Files to processes", "HTTP methods to status codes"]),
        ("http-status", "Which HTTP status code normally means a request succeeded and created a resource?", "201", ["200", "301", "404"]),
        ("subnet", "How many usable host addresses are in a traditional IPv4 /29 subnet?", "6", ["4", "8", "14"]),
    ],
    "HLD": [
        ("cache", "A read-heavy service repeatedly requests the same data. Which design most directly reduces database reads?", "A cache with an appropriate invalidation strategy", ["A larger write queue only", "Disabling indexes", "Sending every request to every database"]),
        ("sharding", "What is the primary purpose of horizontal database sharding?", "Distribute data and load across multiple database nodes", ["Encrypt rows at rest", "Remove the need for backups", "Guarantee every query is strongly consistent"]),
        ("load-balancer", "What does a load balancer commonly do in a horizontally scaled web service?", "Distribute requests across healthy instances", ["Store the only copy of application data", "Compile client code", "Replace authentication"]),
        ("idempotency", "Why use an idempotency key on a payment creation request?", "To prevent retries from creating duplicate payments", ["To make requests anonymous", "To order all database reads", "To compress the response"]),
    ],
    "LLD": [
        ("single-responsibility", "Which statement best describes the Single Responsibility Principle?", "A module should have one focused reason to change", ["A class must contain exactly one method", "Every service must be a singleton", "All classes should inherit from one base"]),
        ("factory", "When is a Factory pattern useful?", "When object creation depends on a choice the caller should not construct directly", ["When sorting integers", "When a function must be recursive", "When storing a constant"]),
        ("strategy", "How does the Strategy pattern make algorithms interchangeable?", "It encapsulates each algorithm behind a common interface", ["It copies every algorithm into the caller", "It uses global mutable state", "It prevents runtime selection"]),
        ("observer", "In an Observer pattern, what happens when the subject changes?", "Registered observers are notified of the change", ["The subject is deleted automatically", "All observers become subclasses", "The subject loses its state"]),
    ],
    "OS": [
        ("process-thread", "Which statement about a process and its threads is generally correct?", "Threads in a process share its address space", ["Each thread has a separate copy of all process memory", "A process cannot contain multiple threads", "Threads never share open files"]),
        ("semaphore", "What is a counting semaphore commonly used for?", "Coordinate access to a pool of multiple identical resources", ["Translate virtual addresses", "Schedule disk sectors alphabetically", "Compress process memory"]),
        ("deadlock", "Which condition is one of the necessary Coffman conditions for deadlock?", "Circular wait", ["Priority inheritance", "Time slicing", "Demand paging"]),
        ("virtual-memory", "What does virtual memory allow an operating system to provide?", "A process address space mapped onto physical memory and storage", ["A guarantee that RAM never fills", "A network address for each thread", "A replacement for CPU registers"]),
    ],
    "DBMS": [
        ("acid", "Which ACID property means committed data survives a system crash?", "Durability", ["Atomicity", "Consistency", "Isolation"]),
        ("normalization", "What is a primary goal of database normalization?", "Reduce redundancy and update anomalies", ["Make every query use a full table scan", "Remove all foreign keys", "Store every value as JSON"]),
        ("index", "What is a common trade-off of adding a database index?", "Faster reads for some queries but extra storage and write cost", ["Faster writes with no storage cost", "Guaranteed faster every query", "Automatic data encryption"]),
        ("isolation", "Which isolation anomaly allows one transaction to read another transaction's uncommitted change?", "Dirty read", ["Lost disk block", "Phantom index", "Checkpoint write"]),
    ],
    "SQL": [
        ("group-by", "Which SQL clause groups rows so aggregate functions can be computed per group?", "GROUP BY", ["ORDER BY", "WHERE", "LIMIT"]),
        ("left-join", "What does a LEFT JOIN retain when the right table has no matching row?", "The left row, with NULLs for right-side columns", ["Only the right row", "Neither row", "All rows from the right table only"]),
        ("window", "What does ROW_NUMBER() OVER (PARTITION BY team ORDER BY score DESC) do?", "Numbers rows separately within each team in score order", ["Counts all teams once", "Deletes duplicate teams", "Groups rows into one aggregate row"]),
        ("null", "Which SQL predicate correctly checks whether a column has no value?", "column IS NULL", ["column = NULL", "column == NULL", "column IN (NULL)"]),
    ],
    "NETWORKING": [
        ("cidr", "How many IPv4 addresses are represented by a /24 prefix?", "256", ["24", "128", "512"]),
        ("tls", "What does TLS primarily provide for a network connection?", "Encryption and integrity, with peer authentication when configured", ["Guaranteed zero latency", "IP address allocation", "Database replication"]),
        ("router", "At which OSI layer does an IP router primarily forward packets?", "Network layer", ["Application layer", "Presentation layer", "Physical layer"]),
        ("nat", "What is a common purpose of network address translation (NAT)?", "Translate addresses between network address spaces", ["Encrypt application payloads", "Resolve host names", "Guarantee packet ordering"]),
    ],
    "DATA-STRUCTURES": [
        ("heap", "Which data structure supports efficient access to the maximum element in a max-heap?", "Binary heap", ["Queue", "Trie", "Disjoint set"]),
        ("hash-table", "What is the expected lookup time of a well-sized hash table?", "O(1)", ["O(log n)", "O(n log n)", "O(n²)"]),
        ("stack", "Which data structure naturally supports matching nested brackets?", "Stack", ["Queue", "Min-heap", "Adjacency matrix"]),
        ("trie", "Which data structure is especially useful for prefix queries on strings?", "Trie", ["Binary indexed tree", "Stack", "Circular queue"]),
    ],
    "ALGORITHMS": [
        ("stable-sort", "What does it mean for a sorting algorithm to be stable?", "Equal-key items retain their relative input order", ["It always runs in O(1)", "It never uses comparisons", "It sorts only unique values"]),
        ("binary-search", "What precondition is required for ordinary binary search on an array?", "The search range is ordered by the searched key", ["The array length must be prime", "All elements must be distinct", "The array must contain zero"]),
        ("dijkstra", "Which edge-weight condition is required for standard Dijkstra's algorithm?", "All edge weights are non-negative", ["All edges have weight one", "The graph must be a tree", "Every vertex has degree two"]),
        ("dynamic-programming", "What makes overlapping subproblems useful for dynamic programming?", "Previously computed subproblem results can be reused", ["Every subproblem must be independent", "The input must be sorted", "The algorithm avoids storing state"]),
    ],
    "WEB-DEVELOPMENT": [
        ("cors", "What does a browser's CORS policy control?", "Whether cross-origin web requests may be made accessible to a page", ["How a server stores passwords", "How CSS selectors are parsed", "How DNS assigns IP addresses"]),
        ("cookie", "Which cookie attribute helps prevent JavaScript from reading the cookie?", "HttpOnly", ["Max-Age", "Path", "Domain"]),
        ("event-loop", "What is the event loop's role in a JavaScript runtime?", "Schedule queued callbacks and tasks for execution", ["Compile CSS into HTML", "Allocate database keys", "Encrypt every function call"]),
        ("http-method", "Which HTTP method is defined as safe and commonly used to retrieve a representation?", "GET", ["POST", "PATCH", "DELETE"]),
    ],
    "CLOUD-COMPUTING": [
        ("elasticity", "What does elasticity mean in cloud computing?", "Resources can scale up or down with demand", ["Data is never replicated", "Every service uses one machine", "Users must provision hardware manually"]),
        ("object-storage", "Which workload is a good fit for object storage?", "Durable storage of unstructured files addressed by object keys", ["Low-latency CPU registers", "Relational joins inside RAM", "Operating-system process scheduling"]),
        ("availability-zone", "Why deploy a service across multiple availability zones?", "Reduce the impact of a single-zone failure", ["Avoid all network communication", "Make one database write faster", "Guarantee zero application bugs"]),
        ("autoscaling", "What is a common signal used by an autoscaling policy?", "Sustained utilization or request demand", ["The source-code line count", "A user's display name", "The color of the dashboard"]),
    ],
    "CYBERSECURITY": [
        ("xss", "What is a key defense against cross-site scripting when displaying user text?", "Context-aware output encoding", ["Concatenate the text into HTML unchanged", "Disable database indexes", "Use a longer URL"]),
        ("sql-injection", "Which practice most directly prevents SQL injection in a parameterized query?", "Bind user values as query parameters", ["Escape only single quotes manually", "Store passwords in plain text", "Use GET instead of POST"]),
        ("csrf", "What does a CSRF attack attempt to exploit?", "A browser's ambient credentials to trigger an unwanted authenticated action", ["A compiler's optimization pass", "A DNS cache's storage limit", "A database's sorting order"]),
        ("least-privilege", "What does the principle of least privilege require?", "Grant only the permissions needed for the task", ["Give every user administrator access", "Share one account across services", "Never rotate credentials"]),
    ],
    "QUANTITATIVE-APTITUDE": [
        ("average", "The average of five values is 12. If a sixth value of 18 is added, what is the new average?", "13", ["12", "14", "15"]),
        ("probability", "A fair six-sided die is rolled once. What is the probability of an even result?", "1/2", ["1/6", "1/3", "2/3"]),
        ("simple-interest", "What simple interest accrues on 1000 at 5% per year for 2 years?", "100", ["50", "105", "200"]),
        ("mixture", "A 2 L drink is 25% juice. How much pure juice does it contain?", "0.5 L", ["0.25 L", "1 L", "1.5 L"]),
    ],
    "LOGICAL-REASONING": [
        ("sequence", "What number comes next in the sequence 2, 6, 12, 20, 30, ...?", "42", ["36", "40", "44"]),
        ("deduction", "All editors are readers. Mira is an editor. Which conclusion follows?", "Mira is a reader", ["Every reader is an editor", "Mira is not a reader", "No conclusion is possible"]),
        ("direction", "A person faces north, turns right, then turns around. Which direction are they facing?", "West", ["North", "East", "South"]),
        ("odd-one-out", "Which item does not belong with the others: square, triangle, circle, cube?", "Cube", ["Square", "Triangle", "Circle"]),
    ],
    "VERBAL-ABILITY": [
        ("subject-verb", "Choose the grammatically correct sentence.", "The list of items is on the desk.", ["The list of items are on the desk.", "The list of items were on the desk.", "The list of items be on the desk."]),
        ("synonym", "Which word is closest in meaning to “concise”?", "Brief", ["Vague", "Lengthy", "Unrelated"]),
        ("preposition", "Choose the correct completion: “She is interested ___ learning algorithms.”", "in", ["on", "at", "by"]),
        ("inference", "A notice says the library closes at 6 p.m. What can be inferred?", "Visitors should leave by closing time", ["The library opens at 6 p.m.", "The library is open all night", "Every book is due at 6 p.m."]),
    ],
    "OTHER": [
        ("git-branch", "What is a Git branch commonly used for?", "Developing a line of changes independently before integration", ["Encrypting a repository", "Replacing the working tree with a database", "Running unit tests automatically"]),
        ("rest", "Which property is expected of a REST stateless interaction?", "Each request contains the context needed to process it", ["The server stores every client conversation in memory", "Every request changes server state", "Clients cannot cache responses"]),
        ("json", "Which value is valid JSON?", "{\"active\":true}", ["{active:true}", "('active', true)", "<active>true</active>"]),
        ("unit-test", "What should a focused unit test primarily verify?", "One small unit's behavior under a specific condition", ["The entire production network", "Every possible user workflow at once", "The speed of the physical disk"]),
    ],
}


def main():
    session = request("/auth/login", {"email": EMAIL, "password": PASSWORD})
    token = session["accessToken"]
    coding_count = 0
    for item in CODING_PROBLEMS:
        draft = request("/problems", {
            "slug": item["slug"],
            "statementMd": item["statement"],
            "questionType": "CODING",
            "category": "DSA",
            "difficulty": item["difficulty"],
            "visibility": "PUBLIC",
        }, token)
        tests = item["generator"]()
        if len(tests) != 50:
            raise RuntimeError(f"{item['slug']} has {len(tests)} generated cases, expected 50")
        bundle = request("/admin/test-bundles", {"tests": tests}, token)
        request(f"/problems/{draft['id']}/revisions", {
            "statementMd": item["statement"],
            "bundleId": bundle["id"],
        }, token)
        request(f"/problems/{draft['id']}/publish", {}, token)
        coding_count += 1
        print(f"Published coding: {item['slug']} ({bundle['testCount']} cases)")

    mcq_count = 0
    for category, questions in MCQ_BANK.items():
        if len(questions) != 4:
            raise RuntimeError(f"{category} must have exactly four MCQs")
        for suffix, prompt, answer, distractors in questions:
            slug = f"{category.lower()}-{suffix}"
            options = [answer, *distractors]
            draft = request("/problems", {
                "slug": slug,
                "statementMd": f"## Question\n\n{prompt}",
                "questionType": "MCQ",
                "category": category,
                "difficulty": "MEDIUM",
                "visibility": "PUBLIC",
                "mcqOptions": options,
                "correctOptions": [0],
                "multipleCorrect": False,
            }, token)
            request(f"/problems/{draft['id']}/publish", {}, token)
            mcq_count += 1
        print(f"Published MCQs: {category} (4)")

    expected_mcqs = len(MCQ_BANK) * 4
    if mcq_count != expected_mcqs:
        raise RuntimeError(f"Published {mcq_count} MCQs; expected {expected_mcqs}")
    print(f"Done: {coding_count} coding problems with 50 tests each; {mcq_count} MCQs.")


if __name__ == "__main__":
    main()
