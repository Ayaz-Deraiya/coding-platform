package org.bhantar.contest.interview;

/** Only the function is editable. Build the runner server-side from a known task. */
record InterviewSolution(int columns, String items, String extras, String fields) {
    static InterviewSolution forTask(String id) {
        return switch (id) {
            case "event-span" -> new InterviewSolution(1,"events","","");
            case "busy-period" -> new InterviewSolution(1,"counts","k","");
            case "maintenance" -> new InterviewSolution(2,"windows","","start, end");
            case "ledger-span" -> new InterviewSolution(1,"adjustments","k","");
            case "batch-capacity" -> new InterviewSolution(1,"sizes","k","");
            case "worker-pool" -> new InterviewSolution(3,"jobs","","start, end, workers");
            case "release-plan" -> new InterviewSolution(3,"changes","","start, end, benefit");
            case "discount-route" -> new InterviewSolution(3,"edges","n","source, destination, fee");
            case "bounded-drift" -> new InterviewSolution(1,"changes","low, high","");
            default -> throw new IllegalArgumentException("Unknown interview exercise");
        };
    }

    private boolean graph() { return extras.equals("n"); }
    private boolean matrix() { return columns>1; }
    private String args(String type) {
        return extras.isEmpty() ? "" : ", "+type+extras.replace(", ",", "+type);
    }

    String sample(String input,String language) {
        var lines=input.lines().toList();
        String[] header=lines.getFirst().split(" ");
        String values=lines.stream().skip(1).map(line->line.replace(" ",", "))
            .map(line->matrix()?"["+line+"]":line).collect(java.util.stream.Collectors.joining(", "));
        StringBuilder call=new StringBuilder("solve([").append(values).append("]");
        if ("c17-gcc".equals(language)) call.append(", ").append(header[graph()?1:0]);
        if (graph()) call.append(", ").append(header[0]);
        else for (int i=1;i<header.length;i++) call.append(", ").append(header[i]);
        return call.append(")").toString();
    }

    String instructions() {
        String shape = matrix() ? "Each row of "+items+" contains "+fields+". " : "";
        return shape+"Return the result from solve. We handle input and output.";
    }

    String starter(String language) {
        return switch(language) {
            case "java21" -> "static long solve(int"+(matrix()?"[][]":"[]")+" "+items+args("int ")+") {\n    // Your logic here\n    return 0L;\n}\n";
            case "python3" -> "def solve("+items+args("")+"):\n    # Your logic here\n    pass\n";
            case "cpp20-gcc" -> "long long solve("+(matrix()?"vector<vector<int>>& ":"vector<int>& ")+items+args("int ")+") {\n    // Your logic here\n    return 0;\n}\n";
            case "c17-gcc" -> "long long solve(int "+items+"[]"+(matrix()?"["+columns+"]":"")+", int length"+args("int ")+") {\n    // Your logic here\n    return 0;\n}\n";
            default -> throw new IllegalArgumentException("Unsupported solve language");
        };
    }

    String wrap(String language,String source) {
        String count=graph()?"m":"n";
        String header=graph()?"n, m":"n"+args("");
        String call="solve(values"+args("")+")";
        String index=matrix()?"values[i][j]":"values[i]";
        return switch(language) {
            case "python3" -> "import sys\nfrom collections import *\nfrom heapq import *\nfrom bisect import *\nfrom itertools import *\nfrom functools import *\n"
                +source+"\n\nif __name__ == '__main__':\n"
                +"    tokens = iter(map(int, sys.stdin.buffer.read().split()))\n"
                +"    "+header+" = "+(header.equals("n")?"next(tokens)":"[next(tokens) for _ in range("+header.split(", ").length+")]")+"\n"
                +"    values = "+(matrix()?"[[next(tokens) for _ in range("+columns+")] for _ in range("+count+")]":"list(tokens)")+"\n"
                +"    print("+call+")\n";
            case "java21" -> "import java.util.*;\nimport java.io.*;\nimport java.math.*;\npublic class Main {\n"
                +source+"\n    public static void main(String[] args) throws Exception {\n"
                +"        StreamTokenizer in = new StreamTokenizer(new BufferedReader(new InputStreamReader(System.in)));\n"
                +"        int "+header+";\n        "+header.replace(", "," = read(in);\n        ")+" = read(in);\n"
                +"        int"+(matrix()?"[][]":"[]")+" values = new int["+count+"]"+(matrix()?"["+columns+"]":"")+";\n"
                +"        for(int i=0;i<"+count+";i++) "+(matrix()?"for(int j=0;j<"+columns+";j++) ":"")+index+" = read(in);\n"
                +"        System.out.println("+call+");\n    }\n"
                +"    private static int read(StreamTokenizer in) throws IOException { in.nextToken(); return (int)in.nval; }\n}\n";
            case "cpp20-gcc" -> "#include <bits/stdc++.h>\nusing namespace std;\n"+source+"\nint main() {\n"
                +"    ios::sync_with_stdio(false);\n    cin.tie(nullptr);\n    int "+header+";\n    cin >> "+header.replace(", "," >> ")+";\n"
                +"    "+(matrix()?"vector<vector<int>> values("+count+", vector<int>("+columns+"));":"vector<int> values(n);")+"\n"
                +"    for(auto& item : values) "+(matrix()?"for(int& value : item) cin >> value;":"cin >> item;")+"\n"
                +"    cout << "+call+" << '\\n';\n}\n";
            case "c17-gcc" -> "#include <stdio.h>\n#include <stdlib.h>\n#include <stdint.h>\n#include <string.h>\n#include <limits.h>\n#include <math.h>\n"
                +source+"\nint main(void) {\n    int "+header+";\n"
                +"    if(scanf(\""+"%d".repeat(header.split(", ").length)+"\", &"+header.replace(", ",", &")+")!="+header.split(", ").length+") return 1;\n"
                +"    int "+(matrix()?"(*values)["+columns+"]":"*values")+" = calloc("+count+" + 1, sizeof *values);\n"
                +"    if (!values) return 1;\n    for(int i=0;i<"+count+";i++) "+(matrix()?"for(int j=0;j<"+columns+";j++) ":"")+"if(scanf(\"%d\", &"+index+")!=1) return 1;\n"
                +"    printf(\"%lld\\n\", solve(values, "+count+args("")+"));\n    free(values);\n    return 0;\n}\n";
            default -> throw new IllegalArgumentException("Unsupported solve language");
        };
    }
}
