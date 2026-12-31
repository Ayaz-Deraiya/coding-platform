import { memo, useMemo } from 'react';
import { indentUnit } from '@codemirror/language';
import { EditorState, Prec } from '@codemirror/state';
import { indentWithTab } from '@codemirror/commands';
import { EditorView, keymap } from '@codemirror/view';
import CodeMirror from '@uiw/react-codemirror';
import { cpp } from '@codemirror/lang-cpp';
import { java } from '@codemirror/lang-java';
import { python } from '@codemirror/lang-python';
import { oneDark } from '@codemirror/theme-one-dark';

const languageFor=(profile?:string)=>{
  if(profile==='python3')return python();
  if(profile==='java21')return java();
  return cpp();
};
const editorSetup={lineNumbers:true,foldGutter:true,indentOnInput:true};
const spaces=[
  EditorState.tabSize.of(4),
  indentUnit.of('    '),
  Prec.highest(keymap.of([indentWithTab])),
  EditorView.contentAttributes.of({'aria-label':'Solution source code',spellcheck:'false',autocapitalize:'off'}),
];
export default memo(function SolutionEditor({profile,initial,locked,wrap,onChange}:{
  profile?:string;initial:string;locked:boolean;wrap:boolean;onChange:(value:string)=>void;
}) {
  const extensions=useMemo(()=>[...spaces,languageFor(profile),...(wrap?[EditorView.lineWrapping]:[])],[profile,wrap]);
  return <div className="candidate-editor-frame">
    <CodeMirror value={initial.replace(/\r\n?/g,'\n')} theme={oneDark} extensions={extensions} onChange={onChange}
      height="100%" indentWithTab={false} editable={!locked} readOnly={locked} basicSetup={editorSetup}/>
  </div>;
});

