package org.bhantar.contest.ai;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.nio.charset.StandardCharsets;
import org.treesitter.TSLanguage;
import org.treesitter.TSNode;
import org.treesitter.TSParser;
import org.treesitter.TSTree;
import org.treesitter.TreeSitterJava;
import org.treesitter.TreeSitterJavascript;
import org.treesitter.TreeSitterPython;

/** Splits supported source files on Tree-sitter declarations instead of arbitrary character ranges. */
final class AiSyntaxChunker {
    private static final int MAX_PARSE_CHARACTERS=250_000;

    record SyntaxChunk(int startLine,int endLine,String syntaxKind,String symbol,String text) {}
    record Function(String name,int line) {}
    record ClassInfo(String name,int line,boolean service,List<Function> methods) {}
    record Symbols(List<ClassInfo> classes,List<Function> functions,boolean complete) {}
    record TypeReference(String owner,String target,int line,String kind) {}
    record JavaReferences(List<TypeReference> references,boolean complete) {}
    private enum Grammar { PYTHON, JAVA, JAVASCRIPT }

    private AiSyntaxChunker() {}

    static boolean supports(String path) {
        return grammar(path)!=null;
    }

    static List<SyntaxChunk> chunk(AiCodeRetriever.SourceFile file) {
        String content=file.content();
        Grammar grammar=grammar(file.path());
        if(grammar==null||content==null||content.isBlank()||content.length()>MAX_PARSE_CHARACTERS)return List.of();

        TSLanguage language=switch(grammar) {
            case PYTHON -> new TreeSitterPython();
            case JAVA -> new TreeSitterJava();
            case JAVASCRIPT -> new TreeSitterJavascript();
        };
        String[] lines=content.split("\\R",-1);
        List<SyntaxChunk> chunks=new ArrayList<>();
        TSParser parser=new TSParser();
        if(!parser.setLanguage(language))return List.of();
        TSTree tree=parser.parseString(null,content);
        collect(tree.getRootNode(),grammar,lines,content.getBytes(StandardCharsets.UTF_8),chunks);
        return List.copyOf(chunks);
    }

    static int countJavaAnnotations(AiCodeRetriever.SourceFile file,String annotation) {
        String content=file.content();
        if(grammar(file.path())!=Grammar.JAVA||content==null||content.isBlank()||content.length()>MAX_PARSE_CHARACTERS)return 0;
        TSParser parser=new TSParser();
        if(!parser.setLanguage(new TreeSitterJava()))return 0;
        TSTree tree=parser.parseString(null,content);
        byte[] bytes=content.getBytes(StandardCharsets.UTF_8);
        Pattern target=Pattern.compile("^@(?:[\\w$]+\\.)*"+Pattern.quote(annotation)+"\\b");
        ArrayDeque<TSNode> pending=new ArrayDeque<>();
        pending.push(tree.getRootNode());
        int count=0;
        while(!pending.isEmpty()){
            TSNode node=pending.pop();
            if((node.getType().equals("annotation")||node.getType().equals("marker_annotation"))
                    &&target.matcher(nodeText(node,bytes)).find())count++;
            for(int index=0;index<node.getNamedChildCount();index++)pending.push(node.getNamedChild(index));
        }
        return count;
    }

    static List<String> routeDeclarations(AiCodeRetriever.SourceFile file){
        Grammar grammar=grammar(file.path());
        String content=file.content();
        if(grammar==null||content==null||content.isBlank()||content.length()>MAX_PARSE_CHARACTERS)return List.of();
        TSLanguage language=switch(grammar){case JAVA->new TreeSitterJava();case PYTHON->new TreeSitterPython();case JAVASCRIPT->new TreeSitterJavascript();};
        TSParser parser=new TSParser();
        if(!parser.setLanguage(language))return List.of();
        byte[] bytes=content.getBytes(StandardCharsets.UTF_8);
        TSTree tree=parser.parseString(null,content);
        List<String> routes=new ArrayList<>();
        ArrayDeque<TSNode> pending=new ArrayDeque<>();pending.push(tree.getRootNode());
        while(!pending.isEmpty()){
            TSNode node=pending.pop();String type=node.getType();String declaration=null;
            if(grammar==Grammar.JAVA&&(type.equals("annotation")||type.equals("marker_annotation"))){
                String value=nodeText(node,bytes);
                if(value.matches("(?s)^@(?:[\\w$]+\\.)*(?:Get|Post|Put|Delete|Patch|Request)Mapping\\b.*"))declaration=value;
            }else if(grammar==Grammar.PYTHON&&type.equals("decorator")){
                String value=nodeText(node,bytes);
                if(value.matches("(?s)^@[\\w.]+\\.(?:get|post|put|delete|patch|head|options|api_route)\\s*\\(.*"))declaration=value;
            }else if(grammar==Grammar.JAVASCRIPT&&type.equals("call_expression")){
                TSNode function=node.getChildByFieldName("function"),arguments=node.getChildByFieldName("arguments");
                if(!function.isNull()&&!arguments.isNull()&&arguments.getNamedChildCount()>0){
                    String name=nodeText(function,bytes);TSNode path=arguments.getNamedChild(0);
                    if(name.matches("(?i)^(?:app|server|api|[\\w$]*router)\\.(?:get|post|put|delete|patch|head|options|all)$")&&path.getType().equals("string"))declaration=name+"("+nodeText(path,bytes)+")";
                }
            }
            if(declaration!=null){String clean=declaration.replaceAll("\\s+"," ");routes.add(file.path()+":"+(node.getStartPoint().getRow()+1)+" | "+clean.substring(0,Math.min(220,clean.length())));}
            for(int index=node.getNamedChildCount()-1;index>=0;index--)pending.push(node.getNamedChild(index));
        }
        return List.copyOf(routes);
    }

    static Symbols symbols(AiCodeRetriever.SourceFile file){
        Grammar grammar=grammar(file.path());String content=file.content();
        if(grammar==null||content==null||content.length()>MAX_PARSE_CHARACTERS)return new Symbols(List.of(),List.of(),false);
        TSLanguage language=switch(grammar){case JAVA->new TreeSitterJava();case PYTHON->new TreeSitterPython();case JAVASCRIPT->new TreeSitterJavascript();};
        TSParser parser=new TSParser();
        if(!parser.setLanguage(language))return new Symbols(List.of(),List.of(),false);
        TSTree tree=parser.parseString(null,content);
        TSNode root=tree.getRootNode();byte[] bytes=content.getBytes(StandardCharsets.UTF_8);
        List<ClassInfo> classes=new ArrayList<>();List<Function> functions=new ArrayList<>();
        collectSymbols(root,grammar,bytes,classes,functions);
        return new Symbols(List.copyOf(classes),List.copyOf(functions),!root.hasError());
    }

    static JavaReferences javaReferences(AiCodeRetriever.SourceFile file){
        String content=file.content();
        if(grammar(file.path())!=Grammar.JAVA||content==null||content.length()>MAX_PARSE_CHARACTERS)return new JavaReferences(List.of(),false);
        TSParser parser=new TSParser();
        if(!parser.setLanguage(new TreeSitterJava()))return new JavaReferences(List.of(),false);
        TSTree tree=parser.parseString(null,content);
        TSNode root=tree.getRootNode();
        List<TypeReference> references=new ArrayList<>();
        collectJavaReferences(root,null,content.getBytes(StandardCharsets.UTF_8),references);
        return new JavaReferences(List.copyOf(references),!root.hasError());
    }

    private static void collectJavaReferences(TSNode node,String owner,byte[] bytes,List<TypeReference> references){
        String type=node.getType();
        if(isClass(type,Grammar.JAVA)){
            TSNode name=node.getChildByFieldName("name");
            if(!name.isNull())owner=nodeText(name,bytes);
        }
        if(owner!=null){
            TSNode reference=null;
            String kind=null;
            if(type.equals("type_identifier")){
                reference=node;kind="type reference";
            }else if(type.equals("method_invocation")||type.equals("field_access")){
                TSNode qualifier=node.getChildByFieldName("object");
                if(!qualifier.isNull()&&qualifier.getType().equals("identifier")){
                    reference=qualifier;kind="qualified access";
                }
            }
            if(reference!=null){
                String target=nodeText(reference,bytes);
                if(!owner.equals(target))references.add(new TypeReference(owner,target,reference.getStartPoint().getRow()+1,kind));
            }
        }
        for(int i=0;i<node.getNamedChildCount();i++)collectJavaReferences(node.getNamedChild(i),owner,bytes,references);
    }

    private static void collectSymbols(TSNode node,Grammar grammar,byte[] bytes,List<ClassInfo> classes,List<Function> functions){
        String type=node.getType();
        if(isClass(type,grammar)){
            TSNode name=node.getChildByFieldName("name"),body=node.getChildByFieldName("body");
            if(name.isNull()||body.isNull())return;
            List<Function> methods=new ArrayList<>();
            for(int i=0;i<body.getNamedChildCount();i++)collectSymbols(body.getNamedChild(i),grammar,bytes,classes,methods);
            boolean service=false;
            if(grammar==Grammar.JAVA){
                for(int i=0;i<node.getNamedChildCount();i++){
                    TSNode child=node.getNamedChild(i);
                    if(!child.getType().equals("modifiers"))continue;
                    for(int j=0;j<child.getNamedChildCount();j++){
                        TSNode annotation=child.getNamedChild(j);
                        if((annotation.getType().equals("annotation")||annotation.getType().equals("marker_annotation"))&&nodeText(annotation,bytes).matches("(?s)^@(?:[\\w$]+\\.)*Service\\b.*"))service=true;
                    }
                }
            }
            classes.add(new ClassInfo(nodeText(name,bytes),node.getStartPoint().getRow()+1,service,List.copyOf(methods)));
            return;
        }
        boolean function=type.equals("method_declaration")||type.equals("function_definition")||type.equals("function_declaration")||type.equals("method_definition");
        if(grammar==Grammar.JAVASCRIPT&&type.equals("variable_declarator")){
            TSNode value=node.getChildByFieldName("value");
            function=!value.isNull()&&List.of("arrow_function","function_expression","generator_function").contains(value.getType());
        }
        if(function){
            TSNode name=node.getChildByFieldName("name");
            if(!name.isNull()&&!nodeText(name,bytes).equals("constructor")&&!nodeText(name,bytes).equals("__init__"))functions.add(new Function(nodeText(name,bytes),node.getStartPoint().getRow()+1));
            return;
        }
        // Do not count nested declarations in unnamed callbacks, initializers or constructors.
        if(List.of("constructor_declaration","arrow_function","function_expression","lambda","static_initializer").contains(type))return;
        for(int i=0;i<node.getNamedChildCount();i++)collectSymbols(node.getNamedChild(i),grammar,bytes,classes,functions);
    }

    private static Grammar grammar(String path) {
        String normalized=path.toLowerCase(Locale.ROOT);
        if(normalized.endsWith(".py"))return Grammar.PYTHON;
        if(normalized.endsWith(".java"))return Grammar.JAVA;
        if(normalized.endsWith(".js")||normalized.endsWith(".jsx")||normalized.endsWith(".mjs")||normalized.endsWith(".cjs"))
            return Grammar.JAVASCRIPT;
        return null;
    }

    private static List<SyntaxChunk> collect(TSNode node,Grammar grammar,String[] lines,byte[] bytes,List<SyntaxChunk> chunks) {
        String type=node.getType();
        if(isClass(type,grammar)) {
            int before=chunks.size();
            for(int index=0;index<node.getNamedChildCount();index++)
                collect(node.getNamedChild(index),grammar,lines,bytes,chunks);
            if(chunks.size()==before)add(node,type,lines,bytes,chunks);
            return chunks;
        }
        if(isUnit(type,grammar)) {
            add(node,type,lines,bytes,chunks);
            return chunks;
        }
        for(int index=0;index<node.getNamedChildCount();index++)
            collect(node.getNamedChild(index),grammar,lines,bytes,chunks);
        return chunks;
    }

    private static boolean isClass(String type,Grammar grammar) {
        return switch(grammar) {
            case PYTHON -> type.equals("class_definition");
            case JAVA -> List.of("class_declaration","interface_declaration","enum_declaration","record_declaration").contains(type);
            case JAVASCRIPT -> type.equals("class_declaration");
        };
    }

    private static boolean isUnit(String type,Grammar grammar) {
        return switch(grammar) {
            case PYTHON -> List.of("decorated_definition","function_definition").contains(type);
            case JAVA -> List.of("method_declaration","constructor_declaration").contains(type);
            case JAVASCRIPT -> List.of("function_declaration","lexical_declaration","variable_declaration","expression_statement").contains(type);
        };
    }

    private static void add(TSNode node,String type,String[] lines,byte[] bytes,List<SyntaxChunk> chunks) {
        int first=Math.max(0,Math.min(lines.length-1,node.getStartPoint().getRow()));
        int last=node.getEndPoint().getRow();
        if(node.getEndPoint().getColumn()==0&&last>first)last--;
        last=Math.max(first,Math.min(lines.length-1,last));
        String text=String.join("\n",java.util.Arrays.copyOfRange(lines,first,last+1));
        TSNode name=node.getChildByFieldName("name");
        String symbol=name.isNull()?type:nodeText(name,bytes);
        chunks.add(new SyntaxChunk(first+1,last+1,type,symbol,text));
    }

    private static String nodeText(TSNode node,byte[] bytes) {
        int first=Math.max(0,Math.min(bytes.length,node.getStartByte()));
        int end=Math.max(first,Math.min(bytes.length,node.getEndByte()));
        return new String(bytes,first,end-first,StandardCharsets.UTF_8).strip();
    }
}
