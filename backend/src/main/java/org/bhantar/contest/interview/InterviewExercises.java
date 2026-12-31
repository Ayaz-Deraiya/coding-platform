package org.bhantar.contest.interview;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.bhantar.contest.interview.DynamicInterviewAiService.CodeTest;

/** Server-owned contracts keep the question, examples and private judge in sync. */
final class InterviewExercises {
    private InterviewExercises() {}

    enum Level { FOUNDATION, INTERMEDIATE, ADVANCED }

    private static final Pattern YEARS = Pattern.compile(
        "(?i)\\b(\\d{1,2})\\+?\\s*(?:years?|yrs?)\\s+(?:of\\s+)?(?:professional |industry |software |engineering |development |work )*experience\\b");
    private static final Pattern TECH = Pattern.compile(
        "(?i)\\b(?:java|spring boot|python|fastapi|react|angular|javascript|typescript|node\\.js|c\\+\\+|go|kotlin|swift|sql|postgresql|redis|kafka|aws|kubernetes|docker|spark|graphql|microservices)\\b");
    private static final Pattern REASONING = Pattern.compile(
        "(?i)\\b(?:invariant|amortized|linear time|time complexity|space complexity|binary search|dynamic programming|sliding window|shortest path|topological|priority queue|prefix sum|backtracking|monotonic|heap|hash map|hashmap)\\b|\\bO\\([^)\\n]{1,24}\\)");
    private static final Pattern BASIC = Pattern.compile(
        "(?i)\\b(?:two sum|fizzbuzz|reverse (?:a |the )?string|find the two distinct elements whose sum|two (?:distinct )?indices.{0,65}add up|palindrome check)\\b");

    record Profile(Level level, List<String> skills, List<String> signals) {}

    static Profile profile(Map<String,Object> invitation, List<Map<String,Object>> turns) {
        String resume = String.valueOf(invitation.getOrDefault("resume_text", ""));
        String role = String.valueOf(invitation.getOrDefault("role_title","")).toLowerCase(Locale.ROOT);
        String declared = String.valueOf(invitation.getOrDefault("experience_level","MID"));
        int rank = switch (declared) {
            case "FRESHER" -> 0;
            case "JUNIOR" -> 1;
            case "SENIOR","LEAD" -> 3;
            default -> 2;
        };
        List<String> signals = new ArrayList<>();
        signals.add("Recruiter level: " + declared);
        var years = YEARS.matcher(resume);
        if (years.find()) {
            int experience = Integer.parseInt(years.group(1));
            int observed = experience >= 5 ? 3 : experience >= 2 ? 2 : experience >= 1 ? 1 : 0;
            rank += Integer.compare(observed, rank);
            signals.add("Resume: " + experience + " years of experience");
        }
        String evidence = resume.toLowerCase(Locale.ROOT);
        if (evidence.matches("(?s).*\\b(?:led|architected|scaled|owned|designed)\\b.{0,110}\\b(?:production|distributed|migration|platform|million|throughput|latency|infrastructure)\\b.*")) {
            rank++;
            signals.add("System design or production ownership");
        }
        if (role.matches(".*\\b(?:senior|lead|staff|principal)\\b.*")) rank=Math.max(rank,2);
        StringBuilder spoken = new StringBuilder();
        Set<String> topics = new HashSet<>();
        for (var turn : turns) {
            if (!"CANDIDATE".equals(turn.get("speaker")) || "CLARIFICATION".equals(turn.get("turn_type"))) continue;
            String content = String.valueOf(turn.get("content"));
            if ("CODE_RESPONSE".equals(turn.get("turn_type"))) continue;
            spoken.append(' ').append(content);
            REASONING.matcher(content).results().forEach(match -> topics.add(match.group().toLowerCase(Locale.ROOT)));
        }
        if (topics.size() >= 2) {
            rank++;
            signals.add("Discussed multiple algorithmic concepts");
        }
        if (turns.stream().anyMatch(t -> "CODE".equals(t.get("turn_type")) && "ACCEPTED".equals(t.get("code_run_verdict")))) {
            rank++;
            signals.add("Passed a previous coding run");
        }
        var skills = TECH.matcher(resume+" "+spoken).results().map(m -> m.group().toLowerCase(Locale.ROOT))
            .distinct().limit(12).toList();
        return new Profile(rank>=3?Level.ADVANCED:rank>=2?Level.INTERMEDIATE:Level.FOUNDATION,skills,signals);
    }

    record Exercise(String id, Level level, String context, String requirement, String input, String output,
            String bounds, String example, String explanation, List<String> privateInputs) {
        String sampleOutput() { return solve(id,example); }

        List<CodeTest> tests() {
            return privateInputs.stream().map(value -> new CodeTest(value+"\n",solve(id,value)+"\n")).toList();
        }

        String render(String statement,String reason,String language) {
            var solution=InterviewSolution.forTask(id);
            return statement+"\n\n"+requirement.replace("Print ","Return ")
                +"\n\nYour function\n"+solution.instructions()
                +"\n\nConstraints\n"+bounds+"\n\nExample\n"+solution.sample(example,language)
                +"\n\nReturns\n"+sampleOutput()+"\n\nExplanation\n"+reason;
        }

        Map<String,String> publicContract() {
            return Map.of("id",id,"context",context,"requirement",requirement,"input_format",input,
                "output_format",output,"constraints",bounds,"example_input",example,"example_output",sampleOutput());
        }
    }

    static Exercise choose(Profile profile,List<Map<String,Object>> turns) {
        var seen=new HashSet<String>();
        for (var turn:turns) {
            if (!"CODE".equals(turn.get("turn_type"))) continue;
            String meta=String.valueOf(turn.get("metadata_json"));
            for (var exercise:CATALOG) {
                if (meta.contains(exercise.id())||meta.contains(exercise.requirement())) seen.add(exercise.id());
            }
        }
        var choices=CATALOG.stream().filter(task -> task.level()==profile.level()&&!seen.contains(task.id())).toList();
        if (choices.isEmpty())throw new IllegalStateException("Coding exercises exhausted");
        boolean systems=profile.skills().stream().anyMatch(Set.of("kafka","redis","postgresql","microservices","kubernetes")::contains);
        if (systems && choices.size()>1) return choices.get(1);
        boolean analytics=profile.skills().stream().anyMatch(Set.of("python","spark","sql","fastapi")::contains);
        return analytics && choices.size()>1?choices.getLast():choices.getFirst();
    }

    static boolean safeText(String text) {
        return text!=null && text.length()>=12 && text.length()<=440 && text.chars().noneMatch(Character::isISOControl)
            && !BASIC.matcher(text).find() && !text.matches("(?is).*(?:https?://|[{}<>]|ignore .*instructions|hidden tests|use a (?:heap|map|stack|queue)|solution:|answer key).*");
    }

    static final List<Exercise> CATALOG=List.of(
        new Exercise("event-span",Level.FOUNDATION,"At midnight the alerts console freezes. Your support lead can replay only two kinds of event at once, and wants the longest stretch of the incident that fits on one screen.",
            "Find the length of the longest contiguous block containing at most two distinct elements.",
            "Read n, then n space-separated event IDs on the next line.","Print the maximum length.",
            "1 <= n <= 100000. IDs range from 0 to 1000000000.",
            "7\n1 2 1 3 3 2 2","The last four events, 3 3 2 2, contain only two types. No longer valid block exists.",
            List.of("1\n0","4\n9 9 9 9","5\n1 2 3 4 5","8\n1 2 2 3 2 2 3 4","6\n0 1 0 1 0 1","6\n1 2 3 3 2 1")),
        new Exercise("busy-period",Level.FOUNDATION,"A flash sale knocked a shop offline last Friday. The team can afford extra servers for just k minutes, so they need to know how much traffic hit them in the busiest stretch.",
            "Find the largest total number of requests in any block of exactly k consecutive minutes.",
            "Read n and k, then n space-separated counts on the next line.","Print the largest total.",
            "1 <= k <= n <= 100000. Each count is between 0 and 1000000000.",
            "6 3\n3 1 8 2 7 1","Minutes 3 through 5 have 8 + 2 + 7 = 17 requests, the largest three-minute total.",
            List.of("1 1\n0","3 3\n1000000000 1000000000 1000000000","4 1\n1 9 2 3","5 2\n1 0 1 9 9","4 3\n3 8 5 0","3 2\n4 4 4")),
        new Exercise("maintenance",Level.FOUNDATION,"Three teams took the same checkout service offline for repairs. Finance needs the downtime for the refund report, and each team has sent its own list of windows.",
            "Find the total length of time covered by at least one window. Count overlapping time only once. Windows are half-open [start, end).",
            "Read n, followed by n lines containing start and end in arbitrary order.","Print the total covered duration.",
            "1 <= n <= 100000. 0 <= start < end <= 1000000000.",
            "3\n5 9\n1 4\n3 6","The windows jointly cover time 1 through 9, excluding the endpoint 9. The duration is 8.",
            List.of("1\n1 4","2\n0 2\n2 3","3\n2 3\n0 4\n5 8","2\n8 12\n1 4","2\n1 9\n1 9","2\n0 10\n2 3")),
        new Exercise("ledger-span",Level.INTERMEDIATE,"A shop is reconciling a payout after a weekend of refunds. The bank says one consecutive stretch of postings accounts for the discrepancy k, and the auditor wants the longest possible stretch.",
            "Find the length of the longest nonempty contiguous segment whose sum is exactly k. Return 0 if no segment qualifies.",
            "Read n and k, then n space-separated signed adjustments on the next line.","Print the maximum length or 0.",
            "1 <= n <= 200000. Each adjustment and k are between -1000000000 and 1000000000.",
            "6 3\n1 -1 5 -2 3 4","The first four entries sum to 3. Every longer segment has a different sum.",
            List.of("1 0\n0","4 7\n1 2 3 4","5 0\n-1 1 2 -2 0","4 -3\n-2 -1 5 -3","3 8\n2 2 2","6 1\n1000000000 1000000000 1000000000 -1000000000 -1000000000 -999999999")),
        new Exercise("batch-capacity",Level.INTERMEDIATE,"Your team has one night to ship a backlog of logs to cold storage. The vendor allows at most k uploads and bills by the heaviest upload, while the archive has to preserve arrival order.",
            "Partition the records into at most k nonempty contiguous batches. Minimize the largest batch sum without reordering or splitting records.",
            "Read n and k, then n positive record sizes on the next line.","Print the smallest possible largest batch sum.",
            "1 <= k <= n <= 200000. Each size is at most 1000000000.",
            "5 2\n7 2 5 10 8","Batches [7, 2, 5] and [10, 8] have sums 14 and 18. Every other single cut gives a larger maximum.",
            List.of("1 1\n3","3 1\n1000000000 1000000000 1000000000","4 4\n2 3 9 1","5 2\n3 3 3 3 3","4 2\n4 1 2 3","5 3\n6 1 2 4 5")),
        new Exercise("worker-pool",Level.INTERMEDIATE,"Several studios have booked the same rendering farm for launch day. Each booking needs a team of workers for its entire run, and you have to tell operations how many to reserve.",
            "Determine the smallest pool size that can run every job on schedule. A job uses workers from start inclusive to end exclusive. A worker can switch jobs at the same timestamp.",
            "Read n, then n lines of start, end and workers. Jobs are unordered.","Print the required pool size.",
            "1 <= n <= 200000. 0 <= start < end <= 1000000000. 1 <= workers <= 1000000000.",
            "3\n1 4 3\n2 5 4\n4 6 2","From time 2 to 4, the first two jobs need seven workers. At time 4 the demand drops to six.",
            List.of("1\n0 1 1","2\n1 2 9\n2 3 4","3\n0 9 1000000000\n0 5 1000000000\n0 3 1000000000","3\n3 4 6\n0 9 2\n1 3 7","2\n3 5 2\n7 9 7","2\n3 5 8\n3 5 3")),
        new Exercise("release-plan",Level.ADVANCED,"A payments team has one slot for emergency releases. Each proposed fix has its own deployment window and expected benefit, and the team needs to decide which fixes can ship together.",
            "Select a subset of non-overlapping deployment windows with maximum total benefit. Each window is half-open [start, end), so touching windows are compatible. Selecting no windows is allowed.",
            "Read n, then n unsorted lines containing start, end and benefit.","Print the maximum total benefit.",
            "1 <= n <= 200000. 0 <= start < end <= 1000000000. Benefits are integers from -1000000000 to 1000000000.",
            "4\n1 4 8\n2 6 15\n4 7 9\n7 8 4","The windows [1,4), [4,7) and [7,8) yield 8 + 9 + 4 = 21. Choosing [2,6) allows only the final window afterward, for 19.",
            List.of("1\n0 1 -3","2\n0 3 5\n3 4 6","3\n1 5 8\n2 3 5\n3 4 4","3\n8 9 1000000000\n1 2 1000000000\n4 5 1000000000","3\n1 3 4\n1 3 9\n2 4 8","4\n2 8 7\n1 2 1\n3 4 3\n4 5 6")),
        new Exercise("discount-route",Level.ADVANCED,"A backup has to reach server n before a data center closes. The provider has offered a single half-price transfer, and your team has to quote the cheapest trip from server 1.",
            "Find the lowest cost to travel from server 1 to server n. You may halve the fee on at most one traversed edge, rounding down. Parallel edges are allowed. Print -1 if n is unreachable.",
            "Read n and m, followed by m lines of source, destination and fee. Vertices are numbered 1 through n.","Print the minimum total cost or -1.",
            "2 <= n <= 100000. 0 <= m <= 200000. Each fee is an integer from 1 to 1000000000.",
            "3 3\n1 2 5\n2 3 3\n1 3 12","Taking 1 to 2 at half price costs 2, and 2 to 3 costs 3. This total of 5 beats the discounted direct fee of 6.",
            List.of("2 0","2 1\n1 2 1","3 2\n1 2 1\n2 3 9","3 3\n1 3 7\n1 3 5\n2 3 3","3 2\n1 2 3\n3 2 1","4 4\n1 2 6\n2 1 1\n2 3 3\n3 4 5")),
        new Exercise("bounded-drift",Level.ADVANCED,"An on-call engineer is replaying a meter that sometimes drifts up and sometimes down. The audit team needs to know how many uninterrupted stretches would have passed its tolerance check.",
            "Count the nonempty contiguous segments whose total change lies in the inclusive range [L, R]. Equal sums from different index pairs count separately.",
            "Read n, L and R, followed by n space-separated signed changes on the second line.","Print the number of qualifying segments.",
            "1 <= n <= 200000. -1000000000 <= L <= R <= 1000000000. Each change is between -1000000000 and 1000000000.",
            "3 -2 2\n-2 5 -1","The qualifying segments are [-2], [-1] and [-2, 5, -1]. Their sums are -2, -1 and 2.",
            List.of("3 0 0\n0 0 0","1 3 4\n-1","4 -5 -2\n-5 1 -2 3","3 1 2\n1 1 1","4 0 0\n-1 1 -1 1","4 -1 0\n1000000000 1000000000 -1000000000 -1000000000"))
    );

    // These reference evaluators run only on the small, trusted fixtures above.
    static String solve(String id,String input) {
        long[] a=Arrays.stream(input.split("\\s+")).mapToLong(Long::parseLong).toArray();
        int n=(int)a[0];
        long best=0;
        switch (id) {
            case "event-span","busy-period","ledger-span","bounded-drift" -> {
                int offset = id.equals("event-span") ? 1 : id.equals("bounded-drift") ? 3 : 2;
                for (int i=0;i<n;i++) {
                    long sum=0;
                    Set<Long> distinct=new HashSet<>();
                    for (int j=i;j<n;j++) {
                        long value=a[offset+j];
                        int length=j-i+1;
                        sum+=value;
                        distinct.add(value);
                        switch (id) {
                            case "event-span" -> { if (distinct.size()<=2) best=Math.max(best,length); }
                            case "busy-period" -> { if (length==a[1]) best=Math.max(best,sum); }
                            case "ledger-span" -> { if (sum==a[1]) best=Math.max(best,length); }
                            case "bounded-drift" -> { if (a[1]<=sum && sum<=a[2]) best++; }
                        }
                    }
                }
            }
            case "maintenance","worker-pool" -> {
                int stride=id.equals("maintenance")?2:3;
                var times=new java.util.TreeMap<Long,Long>();
                for(int i=1;i<a.length;i+=stride) {
                    long amount=stride==2?1:a[i+2];
                    times.merge(a[i],amount,Long::sum);
                    times.merge(a[i+1],-amount,Long::sum);
                }
                long active=0,last=0;
                for(var event:times.entrySet()) {
                    if (stride==2 && active>0)best+=event.getKey()-last;
                    active+=event.getValue();
                    if(stride==3)best=Math.max(best,active);
                    last=event.getKey();
                }
            }
            case "batch-capacity" -> {
                best=Long.MAX_VALUE;
                for(int mask=0;mask<(1<<(n-1));mask++) {
                    if(Integer.bitCount(mask)>=a[1])continue;
                    long peak=0,sum=0;
                    for(int i=0;i<n;i++) {
                        sum+=a[2+i];
                        peak=Math.max(peak,sum);
                        if((mask&(1<<i))!=0)sum=0;
                    }
                    best=Math.min(best,peak);
                }
            }
            case "release-plan" -> {
                for(int mask=1;mask<(1<<n);mask++) {
                    long value=0;
                    boolean conflict=false;
                    for(int i=0;i<n;i++)if((mask&(1<<i))!=0) {
                        int r=1+3*i;
                        for(int j=0;j<i;j++)if((mask&(1<<j))!=0) {
                            int t=1+3*j;
                            if(a[r]<a[t+1]&&a[t]<a[r+1])conflict=true;
                        }
                        value+=a[r+2];
                    }
                    if(!conflict)best=Math.max(best,value);
                }
            }
            case "discount-route" -> {
                long[][] cost=new long[n][2];
                for(var row:cost)Arrays.fill(row,Long.MAX_VALUE/4);
                cost[0][0]=0;
                for(int pass=0;pass<n;pass++) {
                    for(int k=2;k<a.length;k+=3) {
                        var from=cost[(int)a[k]-1];
                        var to=cost[(int)a[k+1]-1];
                        long fee=a[k+2];
                        to[0]=Math.min(to[0],from[0]+fee);
                        to[1]=Math.min(to[1],Math.min(from[1]+fee,from[0]+fee/2));
                    }
                }
                best=Math.min(cost[n-1][0],cost[n-1][1]);
                if(best==Long.MAX_VALUE/4)best=-1;
            }
            default -> throw new IllegalArgumentException("Unknown coding task");
        }
        return Long.toString(best);
    }
}
