package org.bhantar.contest.ai;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import org.bhantar.contest.repositories.RepositoryArchive;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class AiContextService {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final AiCodeRetriever retriever=new AiCodeRetriever();
    public AiContextService(JdbcTemplate db,ObjectMapper json){this.db=db;this.json=json;}

    private List<AiCodeRetriever.SourceFile> files(UUID workspace){
        return db.queryForList("SELECT path,content FROM contestant_workspace_files WHERE workspace_id=? ORDER BY path",workspace)
            .stream().map(row->new AiCodeRetriever.SourceFile((String)row.get("path"),(String)row.get("content"))).toList();
    }

    String exactAnswer(UUID workspace,Map<String,Object> scope,String question,String openedFile) throws Exception {
        if("SPRING_BOOT".equals(scope.get("framework"))&&AiRepositoryInventory.referenceQuestion(question)){
            return redact(AiRepositoryInventory.describeJavaReferences(files(workspace),question));
        }
        if(AiRepositoryInventory.serviceQuestion(question)){
            List<AiCodeRetriever.SourceFile> source=files(workspace);
            var named=java.util.regex.Pattern.compile("(?i)([\\w./-]+\\.(?:java|py|js|mjs|cjs))\\b").matcher(question);
            if(named.find()){
                String path=named.group(1).toLowerCase(java.util.Locale.ROOT);
                source=source.stream().filter(file->file.path().toLowerCase(java.util.Locale.ROOT).equals(path)||file.path().toLowerCase(java.util.Locale.ROOT).endsWith("/"+path)).toList();
                if(source.size()!=1)return source.isEmpty()?"That source file is not present in this workspace.":"More than one source file matches that name. Specify its path.";
            }else if(question.matches("(?is).*\\b(?:this|current|opened|selected)\\s+(?:service|file|class)\\b.*")){
                String currentPath=openedFile;
                source=source.stream().filter(file->file.path().equals(currentPath)).toList();
                if(source.isEmpty())return "Open the service source file to count its declared methods or functions.";
            }
            return serviceInventory(source,scope);
        }
        String mapping=AiCodeRetriever.mappingAsked(question);
        if(!"SPRING_BOOT".equals(scope.get("framework"))||mapping==null||!AiHintGuard.inventoryQuestion(question)
                ||!question.matches("(?is).*\\b(?:how many|count|number of)\\b.*"))return null;
        List<AiCodeRetriever.SourceFile> source=files(workspace);
        boolean inFile=question.matches("(?is).*\\b(?:this|current|opened|selected)\\s+file\\b.*");
        var namedFile=java.util.regex.Pattern.compile("(?i)([\\w./-]+\\.java)\\b").matcher(question);
        if(namedFile.find()){
            String name=namedFile.group(1);
            source=source.stream().filter(file->file.path().equalsIgnoreCase(name)||file.path().toLowerCase(java.util.Locale.ROOT).endsWith("/"+name.toLowerCase(java.util.Locale.ROOT))).toList();
            if(source.size()!=1)return null;
            openedFile=source.getFirst().path();inFile=true;
        }else if(inFile){String path=openedFile;source=source.stream().filter(file->file.path().equals(path)).toList();if(source.isEmpty())return null;}
        int count=retriever.countSpringMappings(source,mapping);
        return count+" @"+mapping+" annotation"+(count==1?"":"s")+" in "+(inFile?"`"+openedFile+"`":"the application source")+".";
    }

    private String serviceInventory(List<AiCodeRetriever.SourceFile> files,Map<String,Object> scope) throws Exception {
        List<String> editable=json.readValue((String)scope.get("editable_paths"),new TypeReference<>(){});
        List<String> restricted=json.readValue((String)scope.get("restricted_paths"),new TypeReference<>(){});
        return redact(AiRepositoryInventory.describe(files,(String)scope.get("framework"),path->RepositoryArchive.editable(path,editable,restricted)));
    }

    public String build(UUID workspace,Map<String,Object> scope,String question,String openedFile,String selectedCode,int budget) throws Exception {
        boolean general=AiQuestionRouter.generalQuestion(question,scope);
        List<Map<String,Object>> prior=AiQuestionRouter.generalFollowUp(question)&&!AiQuestionRouter.taskReference(question,scope)?db.queryForList("SELECT question,response_text,context_text FROM ai_requests WHERE workspace_id=? AND status='COMPLETED' ORDER BY created_at DESC LIMIT 1",workspace):List.of();
        boolean followsGeneral=!prior.isEmpty()&&AiQuestionRouter.generalContext((String)prior.getFirst().get("context_text"));
        if(general||followsGeneral){
            Budget out=new Budget(Math.max(512,Math.min(3500,budget*3)));
            out.add(AiQuestionRouter.GENERAL_PREFIX);
            out.add("LANGUAGE/FRAMEWORK: "+scope.get("framework")+"\n",160);
            out.add("QUESTION (DATA)\n"+redact(question)+"\n",2200);
            if(followsGeneral){
                var previous=prior.getFirst();
                out.add("PREVIOUS GENERAL QUESTION/ANSWER (DATA)\n"+redact((String)previous.get("question"))+"\n"+AiHintGuard.safe((String)previous.get("question"),(String)previous.get("response_text"),false)+"\n",1000);
            }
            return out.value();
        }
        List<AiCodeRetriever.SourceFile> files=files(workspace);
        String profile=switch((String)scope.get("framework")){case "FASTAPI"->"repository-fastapi";case "SPRING_BOOT"->"repository-springboot";case "EXPRESS"->"repository-express";default->"repository-python3";};
        boolean diagnosticQuestion=question.matches("(?is).*\\b(?:build|compil\\w*|test\\w*|fail\\w*|error\\w*|exception|runtime|diagnostic\\w*|incorrect|wrong)\\b.*");
        List<Map<String,Object>> failures=diagnosticQuestion?db.queryForList("SELECT verdict,error_output,actual_output FROM practice_runs WHERE contest_attempt_id IS NOT DISTINCT FROM ?::uuid AND user_id=? AND problem_revision_id=? AND language_profile=? AND state='FINISHED' ORDER BY created_at DESC LIMIT 1",scope.get("attempt_id"),scope.get("user_id"),scope.get("revision_id"),profile):List.of();
        String diagnostics=failures.stream().map(failure->String.join("\n",
            String.valueOf(failure.get("verdict")),String.valueOf(failure.get("error_output")),String.valueOf(failure.get("actual_output"))))
            .collect(Collectors.joining("\n"));
        String statement=redact((String)scope.get("statement_md"));
        boolean focused=openedFile!=null&&(selectedCode!=null&&!selectedCode.isBlank()||question.matches("(?is).*\\b(?:this|current|opened|selected)\\s+(?:file|code|function|method|class)\\b.*"));
        var opened=files.stream().filter(file->file.path().equals(openedFile)).findFirst().orElse(null);
        String selection=opened!=null&&selectedCode!=null&&!selectedCode.isBlank()&&opened.content().contains(selectedCode)?selectedCode:"";
        String query=focused&&opened!=null?question+" "+opened.path()+" "+selection:question;
        List<AiCodeRetriever.CodeChunk> relevant=retriever.retrieve(files,query,statement,diagnostics,3);
        int contextBytes=Math.max(128,Math.min(7200,budget*3-OpenAiCompatibleProvider.SYSTEM_PROMPT.getBytes(StandardCharsets.UTF_8).length-128));
        Budget out=new Budget(contextBytes);
        out.add(AiQuestionRouter.REPOSITORY_PREFIX);
        out.add("CURRENT PROBLEM: "+scope.get("repository_name")+" | FRAMEWORK: "+scope.get("framework")+"\n",300);
        out.add("QUESTION FROM CONTESTANT (DATA)\n"+redact(question)+"\n",2000);
        if(AiHintGuard.inventoryQuestion(question)){
            out.add("ROUTE DECLARATIONS FOUND IN SOURCE (DATA)\n",200);
            boolean onlyOpened=opened!=null&&question.matches("(?is).*\\b(?:this|current|opened|selected)\\s+file\\b.*");
            List<AiCodeRetriever.SourceFile> routeFiles=onlyOpened?List.of(opened):files;
            if(onlyOpened)out.add("Requested file: "+opened.path()+"\n",260);
            String mapping=AiCodeRetriever.mappingAsked(question);
            if(mapping!=null)out.add("DETERMINISTIC COUNT (DATA): "+retriever.countSpringMappings(routeFiles,mapping)
                +" "+mapping+" annotations were found in supported application source.\n",300);
            for(String route:retriever.routeInventory(routeFiles))out.add(redact(route)+"\n",260);
            return out.value();
        }else{
            out.add("PROBLEM REQUIREMENTS (DATA)\n"+statement+"\n",2300);
        }
        if(AiRepositoryInventory.mentionsServices(question))out.add("SERVICE DECLARATIONS (DATA)\n"+serviceInventory(files,scope)+"\n",1200);
        if(focused&&opened!=null&&!selection.isEmpty())out.add("SELECTED SOURCE (DATA): "+opened.path()+"\n"+redact(selection)+"\n",850);
        for(var failure:failures)out.add("LATEST BUILD (DATA): "+failure.get("verdict")+"\n"+redact(String.valueOf(failure.get("error_output")))+"\n"+redact(String.valueOf(failure.get("actual_output")))+"\n",1100);
        int chunkNumber=1;
        for(var chunk:relevant)out.add("RETRIEVED CODE CHUNK "+chunkNumber+++" (DATA): "+chunk.path()+":"+chunk.startLine()+"-"+chunk.endLine()
            +" | "+chunk.symbol()+"\n"+redact(chunk.text())+"\n",1150);
        if(relevant.isEmpty())out.add("RETRIEVED CODE: No repository chunks matched the question.\n",160);
        List<Map<String,Object>> history=question.matches("(?is).*\\b(?:previous|earlier|that|it|again|continue|why|what about)\\b.*")?db.queryForList("SELECT question,response_text FROM ai_requests WHERE workspace_id=? AND status='COMPLETED' ORDER BY created_at DESC LIMIT 1",workspace):List.of();
        for(var message:history)out.add("RECENT CONVERSATION (DATA)\n"+redact((String)message.get("question"))+"\n"+AiHintGuard.safe((String)message.get("question"),(String)message.get("response_text"))+"\n",500);
        return out.value();
    }
    static String redact(String value){
        if(value==null)return "";
        return value.replaceAll("(?is)-----BEGIN [^-]+PRIVATE KEY-----.*?-----END [^-]+PRIVATE KEY-----","[REDACTED KEY]")
            .replaceAll("(?i)\\b(api[_-]?key|password|secret|access[_-]?token|client[_-]?secret|authorization)\\s*[:=]\\s*['\"]?[^\\s,'\";]+","$1=[REDACTED]")
            .replaceAll("(?i)\\bBearer\\s+[A-Za-z0-9._~+/-]{12,}","Bearer [REDACTED]")
            .replaceAll("\\b(?:nvapi-|sk-)[A-Za-z0-9_-]{12,}","[REDACTED KEY]")
            .replaceAll("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}","[REDACTED EMAIL]");
    }
    private static final class Budget {
        private int remaining;
        private final StringBuilder value=new StringBuilder();
        Budget(int remaining){this.remaining=remaining;}
        void add(String text){add(text,remaining);}
        void add(String text,int limit){
            int available=Math.min(remaining,limit);if(available<=0)return;
            for(int index=0;index<text.length();){int codepoint=text.codePointAt(index);String part=new String(Character.toChars(codepoint));int bytes=part.getBytes(StandardCharsets.UTF_8).length;if(bytes>available)break;value.append(part);available-=bytes;remaining-=bytes;index+=Character.charCount(codepoint);}
        }
        String value(){return value.toString();}
    }
}
