import { createContext, useContext, useEffect, useLayoutEffect, useState, type ReactNode } from 'react';

export type Theme = 'light' | 'dark' | 'system';
export type EditorAppearance = 'light' | 'dark' | 'match';
export type Language = 'cpp20-gcc' | 'c17-gcc' | 'java21' | 'python3';
export type Preferences = {theme:Theme;editorAppearance:EditorAppearance;fontSize:number;wordWrap:boolean;compactCatalog:boolean;reduceMotion:boolean;defaultLanguage:Language};
export const defaults:Preferences={theme:'light',editorAppearance:'dark',fontSize:16,wordWrap:false,compactCatalog:false,reduceMotion:false,defaultLanguage:'cpp20-gcc'};
const KEY='online-judge-preferences';

function readPreferences():Preferences {
  try {
    const stored=JSON.parse(localStorage.getItem(KEY)||'{}');
    return {
      theme:['light','dark','system'].includes(stored.theme)?stored.theme:defaults.theme,
      editorAppearance:['light','dark','match'].includes(stored.editorAppearance)?stored.editorAppearance:defaults.editorAppearance,
      fontSize:typeof stored.fontSize==='number'&&stored.fontSize>=12&&stored.fontSize<=22?stored.fontSize:defaults.fontSize,
      wordWrap:stored.wordWrap===true,compactCatalog:stored.compactCatalog===true,reduceMotion:stored.reduceMotion===true,
      defaultLanguage:['cpp20-gcc','c17-gcc','java21','python3'].includes(stored.defaultLanguage)?stored.defaultLanguage:defaults.defaultLanguage,
    };
  }catch{return defaults;}
}

type PreferenceContext={preferences:Preferences;update:<K extends keyof Preferences>(key:K,value:Preferences[K])=>void;reset:()=>void;theme:'light'|'dark';editorTheme:'light'|'dark'};
const Context=createContext<PreferenceContext|null>(null);
export function PreferencesProvider({children}:{children:ReactNode}) {
  const [preferences,setPreferences]=useState(readPreferences);
  const [systemDark,setSystemDark]=useState(()=>window.matchMedia('(prefers-color-scheme: dark)').matches);
  useEffect(()=>{
    const media=window.matchMedia('(prefers-color-scheme: dark)');
    const listener=()=>setSystemDark(media.matches);
    media.addEventListener('change',listener);
    return()=>media.removeEventListener('change',listener);
  },[]);
  const theme=preferences.theme==='system'?(systemDark?'dark':'light'):preferences.theme;
  const editorTheme=preferences.editorAppearance==='match'?theme:preferences.editorAppearance;
  useLayoutEffect(()=>{
    const root=document.documentElement;
    root.dataset.theme=theme;root.dataset.editorTheme=editorTheme;
    root.dataset.compact=String(preferences.compactCatalog);root.dataset.reduceMotion=String(preferences.reduceMotion);
    root.style.setProperty('--oj-editor-font-size',`${preferences.fontSize}px`);
    try{localStorage.setItem(KEY,JSON.stringify(preferences));}catch{}
  },[preferences,theme,editorTheme]);
  function update<K extends keyof Preferences>(key:K,value:Preferences[K]){setPreferences(current=>({...current,[key]:value}));}
  return <Context.Provider value={{preferences,update,reset:()=>setPreferences({...defaults}),theme,editorTheme}}>{children}</Context.Provider>;
}

export function usePreferences(){const value=useContext(Context);if(!value)throw new Error('Preferences provider is unavailable');return value;}
