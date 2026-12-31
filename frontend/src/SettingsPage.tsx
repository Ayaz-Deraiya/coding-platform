import { usePreferences, type Theme, type EditorAppearance, type Language } from './preferences';

export default function SettingsPage(){
  const {preferences,update,reset}=usePreferences();
  return <section className="settings-page" aria-labelledby="settings-heading">
    <div className="settings-heading"><div><h1 id="settings-heading">Settings</h1><p>Choose your display and coding preferences. Changes are saved on this device.</p></div><button className="secondary" onClick={reset}>Reset defaults</button></div>
    <section className="panel settings-group">
      <h2>Appearance</h2>
      <div className="settings-row"><div><strong>Website theme</strong><p>Choose a soft, low-glare dark theme or follow your device.</p></div><div className="theme-options" aria-label="Website theme">{(['light','dark','system'] as Theme[]).map(theme=><button key={theme} className={`theme-option ${preferences.theme===theme?'selected':''}`} aria-pressed={preferences.theme===theme} onClick={()=>update('theme',theme)}><span className={`theme-sample ${theme}`} aria-hidden="true"><i/><i/><i/></span>{theme[0].toUpperCase()+theme.slice(1)}</button>)}</div></div>
      <label className="settings-row"><div><strong>Compact problem list</strong><p>Fit more questions on one screen.</p></div><input type="checkbox" checked={preferences.compactCatalog} onChange={event=>update('compactCatalog',event.target.checked)}/></label>
      <label className="settings-row"><div><strong>Reduce motion</strong><p>Reduce movement and transitions across the site.</p></div><input type="checkbox" checked={preferences.reduceMotion} onChange={event=>update('reduceMotion',event.target.checked)}/></label>
    </section>
    <section className="panel settings-group">
      <h2>Code editor</h2>
      <label className="settings-row"><div><strong>Editor theme</strong><p>Set the editor independently of the website.</p></div><select value={preferences.editorAppearance} onChange={event=>update('editorAppearance',event.target.value as EditorAppearance)}><option value="match">Match website</option><option value="dark">Dark</option><option value="light">Light</option></select></label>
      <label className="settings-row"><div><strong>Font size</strong><p>{preferences.fontSize}px</p></div><input type="range" min="12" max="22" value={preferences.fontSize} onChange={event=>update('fontSize',Number(event.target.value))}/></label>
      <label className="settings-row"><div><strong>Word wrap</strong><p>Keep long code lines within the editor width.</p></div><input type="checkbox" checked={preferences.wordWrap} onChange={event=>update('wordWrap',event.target.checked)}/></label>
      <label className="settings-row"><div><strong>Default language</strong><p>Language selected when opening a DSA question.</p></div><select value={preferences.defaultLanguage} onChange={event=>update('defaultLanguage',event.target.value as Language)}><option value="cpp20-gcc">C++20</option><option value="c17-gcc">C17</option><option value="java21">Java 21</option><option value="python3">Python 3</option></select></label>
    </section>
  </section>;
}
