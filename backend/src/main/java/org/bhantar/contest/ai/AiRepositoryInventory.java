package org.bhantar.contest.ai;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/** Counts static service-layer declarations in the current repository without an AI call. */
final class AiRepositoryInventory {
    private static final Pattern SERVICE=Pattern.compile("(?i)\\bservices?\\b");
    private static final Pattern INVENTORY=Pattern.compile("(?i)\\b(?:how many|number of|count|list|show|which|what are)\\b");
    private static final Pattern EXPLANATION=Pattern.compile("(?i)\\b(?:responsibilit\\w*|responsible|explain|purpose|what (?:does|do)|how (?:does|do))\\b");
    private static final Pattern SOLVE=Pattern.compile("(?i)\\b(?:fix|solve|bug|defect|solution|corrected|replacement)\\b");
    private static final Pattern RELATION=Pattern.compile("(?i)\\b(?:used|uses?|using|injected|injects?|references?|referenced|instantiated|instantiates?|dependencies|depends? on|dependent|calls?|called|consumers?)\\b");
    private static final Pattern REFERENCE_ACTION=Pattern.compile("(?i)\\b(?:where|which|list|show|find|identify|count|how many|what classes|what files)\\b");
    private static final Pattern SOURCE_TARGET=Pattern.compile("(?i)\\b(?:classes?|files?|services?|controllers?|modules?|functions?|methods?|objects?|repository|codebase|project)\\b|(?-i:\\b[A-Z][a-z0-9_]+[A-Z][\\w$]*\\b|\\b(?:is|of|uses|calls|references)\\s+[A-Z][\\w$]*\\b)");
    private static final Pattern CONCEPTUAL=Pattern.compile("(?i)\\b(?:can|does|should|could|may)\\s+(?:a|an|one)\\b|\\b(?:in general|typically|normally|commonly|best practice|how to|how do i|how can i|how should i)\\b");
    private static final Pattern EXCLUDED_CLASS=Pattern.compile("(?i)(?:^Main$|^Application$|.*Application$|.*Controller$|.*Config(?:uration)?$|.*Repository$|.*Dto$|.*Entity$|.*Exception$|.*Request$|.*Response$|.*Test$|.*Tests$)");

    record Unit(String name,String path,int line,List<AiSyntaxChunker.Function> functions,boolean annotated) {}

    private AiRepositoryInventory() {}

    static boolean serviceQuestion(String question){
        return mentionsServices(question)&&INVENTORY.matcher(question).find()&&!SOLVE.matcher(question).find()&&!EXPLANATION.matcher(question).find()&&!referenceQuestion(question);
    }

    static boolean referenceQuestion(String question){
        return REFERENCE_ACTION.matcher(question).find()&&RELATION.matcher(question).find()&&SOURCE_TARGET.matcher(question).find()&&!SOLVE.matcher(question).find()&&!CONCEPTUAL.matcher(question).find();
    }

    /** Resolve actual Java type declarations and reference sites across every application file. */
    static String describeJavaReferences(List<AiCodeRetriever.SourceFile> files,String question){
        List<AiCodeRetriever.SourceFile> javaFiles=files.stream().filter(AiCodeRetriever::isApplicationSource)
            .filter(file->file.path().endsWith(".java")).sorted(Comparator.comparing(AiCodeRetriever.SourceFile::path)).toList();
        Map<String,AiSyntaxChunker.ClassInfo> declarations=new LinkedHashMap<>();
        List<String> incomplete=new ArrayList<>();
        for(var file:javaFiles){
            var symbols=AiSyntaxChunker.symbols(file);
            if(!symbols.complete())incomplete.add(file.path());
            for(var cls:symbols.classes())declarations.putIfAbsent(cls.name(),cls);
        }
        Set<String> questionWords=Set.copyOf(java.util.Arrays.asList(question.toLowerCase(Locale.ROOT).split("[^a-z0-9_$]+")));
        var explicit=declarations.values().stream().filter(cls->questionWords.contains(cls.name().toLowerCase(Locale.ROOT))&&!cls.name().equalsIgnoreCase("Service")).map(AiSyntaxChunker.ClassInfo::name).toList();
        List<String> targets=explicit;
        if(targets.isEmpty()&&mentionsServices(question))targets=declarations.values().stream()
            .filter(cls->cls.service()||cls.name().endsWith("Service")).map(AiSyntaxChunker.ClassInfo::name).toList();
        if(targets.isEmpty())return "I couldn't identify a matching source class. Specify its class name from the workspace.";
        Set<String> targetNames=Set.copyOf(targets);
        Map<String,List<String>> uses=new LinkedHashMap<>();
        for(var file:javaFiles){
            var references=AiSyntaxChunker.javaReferences(file);
            for(var reference:references.references()){
                if(!targetNames.contains(reference.target()))continue;
                String owner="`"+reference.owner()+"` — `"+file.path()+"`";
                String evidence="`"+reference.target()+"` ("+reference.kind()+", line "+reference.line()+")";
                var sites=uses.computeIfAbsent(owner,key->new ArrayList<>());
                if(!sites.contains(evidence))sites.add(evidence);
            }
        }
        StringBuilder answer=new StringBuilder();
        answer.append("Searched the current Java application source for ").append(String.join(", ",targets.stream().map(name->"`"+name+"`").toList())).append(".\n\n");
        if(uses.isEmpty())answer.append("No other class contains a matching type reference or qualified access.");
        else{
            answer.append(uses.size()).append(uses.size()==1?" referencing class:\n\n":" referencing classes:\n\n");
            int index=1;
            for(var entry:uses.entrySet())answer.append(index++).append(". ").append(entry.getKey()).append(" — ").append(String.join(", ",entry.getValue())).append("\n");
            answer.append("\nType references include declarations and object creation. Qualified accesses may include static member calls.");
        }
        if(!incomplete.isEmpty())answer.append("\n\nPartial result: syntax could not be fully parsed in ").append(String.join(", ",incomplete)).append(".");
        return answer.toString().strip();
    }

    static boolean mentionsServices(String question){return SERVICE.matcher(question).find();}

    static String describe(List<AiCodeRetriever.SourceFile> files,String framework,Predicate<String> editable){
        boolean java="SPRING_BOOT".equals(framework);
        List<Unit> declared=new ArrayList<>(),fallback=new ArrayList<>();
        List<String> incomplete=new ArrayList<>();
        for(var file:files.stream().filter(AiCodeRetriever::isApplicationSource).sorted(Comparator.comparing(AiCodeRetriever.SourceFile::path)).toList()){
            var symbols=AiSyntaxChunker.symbols(file);
            if(!symbols.complete())incomplete.add(file.path());
            boolean serviceFolder=file.path().toLowerCase(Locale.ROOT).matches("(?:.*[/])?services?/.*");
            if(java&&file.path().endsWith(".java")){
                for(var cls:symbols.classes()){
                    Unit unit=new Unit(cls.name(),file.path(),cls.line(),cls.methods(),cls.service());
                    if(cls.service()||serviceFolder||cls.name().endsWith("Service"))declared.add(unit);
                    else if(editable.test(file.path())&&!EXCLUDED_CLASS.matcher(cls.name()).matches())fallback.add(unit);
                }
            }else if(!java){
                String name=file.path().substring(file.path().lastIndexOf('/')+1);
                if(!serviceFolder&&!name.matches("(?i).*(?:service|services)\\.(?:py|js|jsx|mjs|cjs)$"))continue;
                List<AiSyntaxChunker.Function> functions=new ArrayList<>(symbols.functions());
                for(var cls:symbols.classes())functions.addAll(cls.methods());
                if(!functions.isEmpty())declared.add(new Unit(name,file.path(),1,List.copyOf(functions),false));
            }
        }
        long annotated=declared.stream().filter(Unit::annotated).count();
        boolean inferred=java&&annotated==0;
        if(inferred)declared.addAll(fallback);
        declared.sort(Comparator.comparing(Unit::path).thenComparingInt(Unit::line));
        StringBuilder answer=new StringBuilder();
        if(declared.isEmpty())answer.append("No identifiable service-layer declarations in the inspected source.");
        else{
            answer.append(declared.size()).append(java?(declared.size()==1?" service-layer class":" service-layer classes"):(declared.size()==1?" service module":" service modules")).append(" found.\n\n");
            if(java)answer.append(annotated).append(" Spring `@Service` class").append(annotated==1?"":"es").append(".\n\n");
            if(inferred)answer.append("The unannotated classes below are the editable business-logic modules.\n\n");
            for(Unit unit:declared){
                int count=unit.functions().size();
                answer.append("- `").append(unit.name()).append("` — ").append(count).append(java?" method":" function").append(count==1?"":"s");
                if(!unit.functions().isEmpty())answer.append(" (").append(String.join(", ",unit.functions().stream().map(f->"`"+f.name()+"`").toList())).append(")");
                answer.append(" — `").append(unit.path()).append(":"+unit.line()).append("`\n");
            }
            answer.append("\nCounts cover named declarations; constructors and nested callbacks are excluded.");
        }
        if(!incomplete.isEmpty())answer.append("\n\nPartial result: syntax errors or unsupported parsing in ").append(String.join(", ",incomplete)).append(".");
        return answer.toString();
    }
}
