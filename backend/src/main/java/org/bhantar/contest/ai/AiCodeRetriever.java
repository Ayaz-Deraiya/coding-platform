package org.bhantar.contest.ai;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Creates local sparse code embeddings and ranks chunks with cosine and BM25. */
final class AiCodeRetriever {
    private static final int CHUNK_CHARACTERS=2200;
    private static final int CHUNK_OVERLAP=220;
    private static final int MAX_CHUNKS=5;
    private static final Pattern ENDPOINT=Pattern.compile("(?is)(?:@(?:Get|Post|Put|Delete|Patch|Request)Mapping\\b|@[\\w.]+\\.(?:get|post|put|delete|patch)\\s*\\(|\\b\\w+\\s*\\.\\s*(?:get|post|put|delete|patch)\\s*\\()");
    private static final Pattern MAPPING_QUESTION=Pattern.compile("(?i)\\b(get|post|put|delete|patch|request)\\s*mappings?\\b");
    private static final Pattern TEST_SOURCE=Pattern.compile("(?i)(?:^|[/\\\\])(?:test|tests|__tests__)(?:[/\\\\]|$)|\\.(?:test|spec)\\.[^.]+$");
    private static final Pattern WORD=Pattern.compile("[A-Za-z][A-Za-z0-9]*|[0-9]+");
    private static final Pattern SOURCE_QUESTION=Pattern.compile("(?i)\\b(?:services?|functions?|methods?|classes?|controllers?|implementations?|code|routes?|endpoints?|compil\\w*|runtime|exception)\\b");
    private static final Set<String> STOP_WORDS=Set.of(
        "a","about","above","after","again","all","also","am","an","and","any","are","as","at","be","because","been","before",
        "being","below","between","both","but","by","can","could","did","do","does","doing","down","during","each","few","for",
        "from","further","get","got","had","has","have","having","he","her","here","hers","him","his","how","i","if","in","into",
        "is","it","its","itself","just","me","more","most","my","no","nor","not","of","off","on","once","only","or","other",
        "our","out","over","own","same","she","should","so","some","such","than","that","the","their","them","then","there",
        "these","they","this","those","through","to","too","under","until","up","very","was","we","were","what","when","where",
        "which","while","who","why","will","with","would","you","your"
    );

    record SourceFile(String path,String content) {}
    record CodeChunk(String path,int startLine,int endLine,String text,String syntaxKind,String symbol,Map<String,Integer> terms) {}
    private record Ranked(CodeChunk chunk,double cosine,double bm25) {}

    List<CodeChunk> retrieve(List<SourceFile> files,String question,String statement,String diagnostics,int limit) {
        List<CodeChunk> chunks=files.stream().sorted(Comparator.comparing(SourceFile::path))
            .flatMap(file->chunk(file).stream()).toList();
        if(chunks.isEmpty())return List.of();

        Map<String,Integer> documentFrequency=new HashMap<>();
        long totalTerms=0;
        for(CodeChunk chunk:chunks){
            for(String term:chunk.terms().keySet())documentFrequency.merge(term,1,Integer::sum);
            totalTerms+=chunk.terms().values().stream().mapToInt(Integer::intValue).sum();
        }
        double averageLength=Math.max(1.0,(double)totalTerms/chunks.size());
        Map<String,Double> query=queryTerms(question,statement,diagnostics,documentFrequency,chunks.size());
        if(query.isEmpty())return List.of();
        double queryNorm=Math.sqrt(query.entrySet().stream().mapToDouble(entry->{
            double idf=idf(documentFrequency.getOrDefault(entry.getKey(),0),chunks.size());
            return square(entry.getValue()*idf);
        }).sum());
        if(queryNorm==0)return List.of();

        List<Ranked> ranked=new ArrayList<>(chunks.size());
        for(CodeChunk chunk:chunks){
            double dot=0,documentNorm=0,bm25=0;
            int length=chunk.terms().values().stream().mapToInt(Integer::intValue).sum();
            for(var term:chunk.terms().entrySet()){
                double idf=idf(documentFrequency.getOrDefault(term.getKey(),0),chunks.size());
                double tf=term.getValue();
                documentNorm+=square((1+Math.log(tf))*idf);
                Double queryWeight=query.get(term.getKey());
                if(queryWeight!=null){
                    dot+=queryWeight*idf*(1+Math.log(tf))*idf;
                    double bm25Idf=Math.log(1+(chunks.size()-documentFrequency.get(term.getKey())+0.5)/(documentFrequency.get(term.getKey())+0.5));
                    double normalizedTf=(tf*2.2)/(tf+1.2*(0.25+0.75*length/averageLength));
                    bm25+=queryWeight*bm25Idf*normalizedTf;
                }
            }
            double cosine=dot/(Math.sqrt(documentNorm)*queryNorm);
            ranked.add(new Ranked(chunk,cosine,bm25));
        }

        double maxBm25=ranked.stream().mapToDouble(Ranked::bm25).max().orElse(0);
        boolean sourceQuestion=SOURCE_QUESTION.matcher(question==null?"":question).find();
        ranked.sort(Comparator.comparingDouble((Ranked item)->score(item,maxBm25,sourceQuestion))
            .reversed().thenComparing(item->item.chunk().path()).thenComparingInt(item->item.chunk().startLine()));
        List<CodeChunk> result=new ArrayList<>();
        Map<String,Integer> chunksPerFile=new HashMap<>();
        for(Ranked item:ranked){
            double score=score(item,maxBm25,sourceQuestion);
            if(score<=0)break;
            if(chunksPerFile.getOrDefault(item.chunk().path(),0)>=2)continue;
            result.add(item.chunk());
            chunksPerFile.merge(item.chunk().path(),1,Integer::sum);
            if(result.size()>=Math.max(1,Math.min(MAX_CHUNKS,limit)))break;
        }
        return List.copyOf(result);
    }

    private static double score(Ranked item,double maxBm25,boolean sourceQuestion){
        double score=.7*item.cosine()+.3*(maxBm25==0?0:item.bm25()/maxBm25);
        if(!sourceQuestion)return score;
        boolean source=AiSyntaxChunker.supports(item.chunk().path())&&!TEST_SOURCE.matcher(item.chunk().path()).find();
        return score*(source?2.5:.35);
    }

    static boolean endpointQuestion(String question){
        return question!=null&&(question.matches("(?is).*\\b(?:endpoint|endpoints|route|routes|api|controller)s?\\b.*")
            ||MAPPING_QUESTION.matcher(question).find());
    }

    static String mappingAsked(String question){
        if(question==null)return null;
        Matcher matcher=MAPPING_QUESTION.matcher(question);
        if(!matcher.find())return null;
        String verb=matcher.group(1).toLowerCase(Locale.ROOT);
        return Character.toUpperCase(verb.charAt(0))+verb.substring(1)+"Mapping";
    }

    int countSpringMappings(List<SourceFile> files,String mapping){
        return files.stream().filter(AiCodeRetriever::isApplicationSource)
            .mapToInt(file->AiSyntaxChunker.countJavaAnnotations(file,mapping)).sum();
    }

    List<String> routeInventory(List<SourceFile> files){
        return files.stream().filter(AiCodeRetriever::isApplicationSource).sorted(Comparator.comparing(SourceFile::path))
            .flatMap(file->AiSyntaxChunker.routeDeclarations(file).stream()).toList();
    }

    static boolean isApplicationSource(SourceFile file){
        return AiSyntaxChunker.supports(file.path())&&!TEST_SOURCE.matcher(file.path()).find();
    }

    private static Map<String,Double> queryTerms(String question,String statement,String diagnostics,
                                                  Map<String,Integer> documentFrequency,int documentCount){
        Map<String,Double> query=new LinkedHashMap<>();
        addTerms(query,terms(question),3.0);
        if(SOURCE_QUESTION.matcher(question==null?"":question).find()){
            if(question.matches("(?is).*\\b(?:functions?|methods?)\\b.*"))addTerms(query,terms("function method declaration"),2.0);
            if(question.matches("(?is).*\\bservices?\\b.*"))addTerms(query,terms("service class module"),2.0);
        }
        if(endpointQuestion(question))
            addTerms(query,terms("endpoint endpoints route routes API GetMapping PostMapping PutMapping DeleteMapping PatchMapping GET POST PUT DELETE PATCH"),4.0);
        String mapping=mappingAsked(question);
        if(mapping!=null)addTerms(query,terms(mapping),8.0);
        addTerms(query,terms(diagnostics),2.5);
        Map<String,Integer> statementTerms=terms(statement);
        statementTerms.entrySet().stream()
            .sorted(Comparator.comparingDouble((Map.Entry<String,Integer> entry)->
                (1+Math.log(entry.getValue()))*idf(documentFrequency.getOrDefault(entry.getKey(),0),documentCount)).reversed())
            .limit(40)
            .forEach(entry->query.merge(entry.getKey(),0.35*(1+Math.log(entry.getValue())),Double::sum));
        return query;
    }

    private static void addTerms(Map<String,Double> target,Map<String,Integer> source,double weight){
        source.forEach((term,count)->target.merge(term,weight*(1+Math.log(count)),Double::sum));
    }

    private static Map<String,Integer> terms(String text){
        Map<String,Integer> result=new HashMap<>();
        if(text==null||text.isBlank())return result;
        String expanded=text.replaceAll("([a-z0-9])([A-Z])","$1 $2").replace('_',' ');
        Matcher matcher=WORD.matcher(expanded);
        while(matcher.find()){
            String term=matcher.group().toLowerCase(Locale.ROOT);
            term=switch(term){case "services"->"service";case "functions"->"function";case "methods"->"method";case "classes"->"class";case "controllers"->"controller";case "modules"->"module";default->term;};
            if(term.length()>1&&!STOP_WORDS.contains(term))result.merge(term,1,Integer::sum);
        }
        return result;
    }

    private static List<CodeChunk> chunk(SourceFile file){
        String content=file.content();
        if(content==null||content.isBlank())return List.of();
        List<AiSyntaxChunker.SyntaxChunk> syntax=AiSyntaxChunker.chunk(file);
        if(!syntax.isEmpty()){
            List<CodeChunk> parsed=new ArrayList<>();
            for(AiSyntaxChunker.SyntaxChunk item:syntax)
                split(file,item.startLine(),item.endLine(),item.text(),item.syntaxKind(),item.symbol(),parsed);
            return parsed;
        }
        List<Integer> lineStarts=new ArrayList<>();
        lineStarts.add(0);
        for(int index=0;index<content.length();index++)if(content.charAt(index)=='\n')lineStarts.add(index+1);
        List<CodeChunk> chunks=new ArrayList<>();
        int start=0;
        while(start<content.length()){
            int end=Math.min(content.length(),start+CHUNK_CHARACTERS);
            if(end<content.length()){
                int paragraph=content.lastIndexOf("\n\n",end-2);
                int line=content.lastIndexOf('\n',end-1);
                int boundary=paragraph>start+CHUNK_CHARACTERS/2?paragraph+2:line>start+CHUNK_CHARACTERS/2?line+1:end;
                end=Math.max(start+1,boundary);
            }
            int nextStart=end;
            if(end<content.length()){
                nextStart=Math.max(start+1,end-CHUNK_OVERLAP);
                int nextLine=content.indexOf('\n',nextStart);
                if(nextLine>=0&&nextLine<end)nextStart=nextLine+1;
                if(nextStart<=start)nextStart=end;
            }
            int startLine=lineAt(lineStarts,start),endLine=lineAt(lineStarts,Math.max(start,end-1));
            String text=content.substring(start,end);
            addChunk(file,startLine,endLine,text,"text","",chunks);
            if(end==content.length())break;
            start=nextStart;
        }
        return chunks;
    }

    private static void split(SourceFile file,int startLine,int endLine,String text,String syntaxKind,String symbol,
                              List<CodeChunk> chunks){
        if(text.length()<=CHUNK_CHARACTERS){
            addChunk(file,startLine,endLine,text,syntaxKind,symbol,chunks);
            return;
        }
        String[] lines=text.split("\\R",-1);
        int first=0;
        while(first<lines.length){
            int last=first;
            int characters=0;
            while(last<lines.length&&(characters+lines[last].length()+(last>first?1:0)<=CHUNK_CHARACTERS||last==first)){
                characters+=lines[last].length()+(last>first?1:0);
                last++;
            }
            String part=String.join("\n",java.util.Arrays.copyOfRange(lines,first,last));
            int chunkStart=startLine+first;
            int chunkEnd=Math.min(endLine,chunkStart+last-first-1);
            addChunk(file,chunkStart,chunkEnd,part,syntaxKind,symbol,chunks);
            first=last;
        }
    }

    private static void addChunk(SourceFile file,int startLine,int endLine,String text,String syntaxKind,String symbol,
                                 List<CodeChunk> chunks){
        String routeTerms=ENDPOINT.matcher(text).find()?" endpoint endpoints route routes api mapping get post put delete patch ":"";
        Map<String,Integer> chunkTerms=terms(file.path()+" "+syntaxKind+" "+symbol+" "+routeTerms+" "+text);
        chunks.add(new CodeChunk(file.path(),startLine,endLine,text,syntaxKind,symbol,Map.copyOf(chunkTerms)));
    }

    private static int lineAt(List<Integer> starts,int offset){
        int low=0,high=starts.size();
        while(low<high){
            int middle=(low+high)>>>1;
            if(starts.get(middle)<=offset)low=middle+1;
            else high=middle;
        }
        return low;
    }

    private static double idf(int frequency,int documentCount){
        return 1+Math.log((documentCount+1.0)/(frequency+1.0));
    }

    private static double square(double value){return value*value;}
}
