export type RepositoryDraft={version:number;files:Record<string,string>};

export function recoverRepositoryDraft(server:RepositoryDraft,pending:RepositoryDraft){
  const files=Object.fromEntries(Object.entries(pending.files).filter(([path,content])=>server.files[path]!==content));
  return {files,conflict:server.version!==pending.version&&Object.keys(files).length>0};
}
