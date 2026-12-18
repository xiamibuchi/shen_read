import {EditorState, Compartment} from '@codemirror/state';
import {EditorView, lineNumbers, highlightActiveLine, keymap, drawSelection} from '@codemirror/view';
import {history, historyKeymap, defaultKeymap, indentWithTab, undo, redo} from '@codemirror/commands';
import {syntaxHighlighting, HighlightStyle, bracketMatching, foldGutter, foldKeymap} from '@codemirror/language';
import {tags} from '@lezer/highlight';
import {autocompletion, completeFromList, startCompletion, closeBrackets, closeBracketsKeymap} from '@codemirror/autocomplete';
import {search, searchKeymap, openSearchPanel} from '@codemirror/search';
import {lintGutter, setDiagnostics, nextDiagnostic} from '@codemirror/lint';
import {DocumentTransfer, CHUNK_SIZE, MAX_LENGTH, completionOptions} from './document.js';
import {languageExtension, detectLanguage} from './languages.js';

let view, config, revision = 0, dirty = false, timer, worker, pendingSave = false, saveAttempts = 0, formatting = false;
let nativeComposing = false;
const isComposing = () => Boolean(nativeComposing || view?.compositionStarted || view?.composing);
const transfer = new DocumentTransfer();
const appearance = new Compartment();
const languageMode = new Compartment();
const emit = (type, values = {}) => window.editorBridge.postMessage(JSON.stringify({type, revision, ...values}));
function fitViewport() {
  if (!view) return;
  const height = `${window.innerHeight}px`;
  document.documentElement.style.height = height;
  document.body.style.height = height;
  document.getElementById('editor').style.height = height;
  view.dom.style.height = height;
  view.requestMeasure();
}
window.addEventListener('resize', fitViewport);
function theme(colors) {
  document.documentElement.style.setProperty('--paper', colors.background);
  document.documentElement.style.setProperty('--ink', colors.foreground);
  return [syntaxHighlighting(HighlightStyle.define([
    {tag: [tags.keyword, tags.propertyName, tags.tagName], color: colors.primary, fontWeight: 'bold'},
    {tag: [tags.string, tags.number, tags.attributeValue], color: colors.secondary},
    {tag: tags.comment, color: colors.secondary, fontStyle: 'italic'},
  ])), EditorView.theme({
    '&': {color: colors.foreground, backgroundColor: colors.background},
    '.cm-content': {caretColor: colors.primary},
    '&.cm-focused': {outline: 'none'},
    '&.cm-focused .cm-cursor': {borderLeftColor: colors.primary},
    '.cm-gutters': {color: colors.secondary, backgroundColor: colors.background, border: 'none'},
    '.cm-activeLine, .cm-activeLineGutter': {backgroundColor: colors.surface},
    '&.cm-focused .cm-selectionBackground, .cm-selectionBackground, ::selection': {backgroundColor: colors.selection},
    '.cm-tooltip, .cm-panels': {backgroundColor: colors.surface, color: colors.foreground, borderColor: colors.secondary},
    '.cm-search input, .cm-search button': {background: colors.background, color: colors.foreground},
  }, {dark: colors.dark})];
}
function validateLater() {
  clearTimeout(timer);
  if (config.readOnly || config.language !== 'json' || !worker) return;
  timer = setTimeout(() => {
    if (isComposing()) { validateLater(); return; }
    worker.postMessage({revision, text: view.state.doc.toString()});
  }, 1200);
}
function mount(text) {
  config.language = detectLanguage(config.language, text);
  const options = completionOptions(config.completions || []);
  view = new EditorView({parent: document.getElementById('editor'),
    state: EditorState.create({doc: text, extensions: [
      lineNumbers(), history(), drawSelection(), highlightActiveLine(), foldGutter(), bracketMatching(),
      languageMode.of(languageExtension(config.language)),
      appearance.of(theme(config.colors)), search({top: true}), lintGutter(),
      EditorState.readOnly.of(config.readOnly), EditorView.editable.of(!config.readOnly),
      EditorView.contentAttributes.of({'aria-label': config.label, 'autocapitalize': 'off', 'autocorrect': 'off', 'spellcheck': 'false'}),
      autocompletion({activateOnTyping: false, ...(options.length ? {override: [completeFromList(options)]} : {})}),
      closeBrackets(), keymap.of([...closeBracketsKeymap, ...defaultKeymap, ...historyKeymap,
        ...searchKeymap, ...foldKeymap, indentWithTab]),
      EditorView.updateListener.of(update => {
        if (update.docChanged) {
          revision++; dirty = true;
          emit('changed', {dirty, length: view.state.doc.length}); validateLater();
        }
      }),
    ]})});
  try {
    worker = new Worker('validator.js');
    worker.onerror = () => {
      worker?.terminate(); worker = null; formatting = false;
      emit('busy', {message:'false'});
      emit('notice', {message:'自动诊断暂不可用，请检查系统 WebView。'});
    };
    worker.onmessage = ({data}) => {
      if (data.kind === 'format') {
        formatting = false; emit('busy', {message: 'false'});
        if (data.revision !== revision || isComposing()) {
          emit('notice', {message:'文本已变化，本次格式化未应用。'}); return;
        }
        if (data.formatted !== undefined && data.formatted.length <= MAX_LENGTH) {
          view.dispatch({changes:{from:0, to:view.state.doc.length, insert:data.formatted}});
        } else emit('notice', {message:data.diagnostics[0]?.message || '格式化结果过大'});
        return;
      }
      if (data.revision !== revision || isComposing()) return;
      view.dispatch(setDiagnostics(view.state, data.diagnostics));
      emit('diagnostics', {count: data.diagnostics.length, message: data.diagnostics[0]?.message || ''});
    };
  } catch { emit('notice', {message: '自动诊断暂不可用，可保存后使用规则调试检查。'}); }
  validateLater();
  requestAnimationFrame(() => {
    fitViewport();
    emit('ready', {language: config.language, length: view.state.doc.length});
  });
}
function snapshot() {
  if (isComposing()) {
    if (++saveAttempts < 20) { setTimeout(snapshot, 50); return; }
    pendingSave = false; emit('notice', {message: '请先确认或取消输入法候选词，再点保存。'}); return;
  }
  const doc = view.state.doc;
  const snapshotRevision = revision;
  emit('snapshotStart', {revision: snapshotRevision, length: doc.length});
  let index = 0;
  function sendChunk() {
    if (index * CHUNK_SIZE < doc.length) {
      const from = index * CHUNK_SIZE;
      emit('snapshotChunk', {revision: snapshotRevision, index, text: doc.sliceString(from, Math.min(from + CHUNK_SIZE, doc.length))});
      index++; setTimeout(sendChunk, 0);
    } else { emit('snapshotEnd', {revision: snapshotRevision, chunks: index}); pendingSave = false; }
  }
  sendChunk();
}
window.editorApi = {
  nativeComposition(active) {nativeComposing = active; if (!active) validateLater();},
  state() {return view ? {revision, composing:isComposing(), length:view.state.doc.length,
    anchor:view.state.selection.main.anchor, head:view.state.selection.main.head} : null;},
  begin(value) {config = value; transfer.reset();},
  append(index, text) {transfer.append(index, text);},
  finish(length) {mount(transfer.finish(length)); transfer.reset();},
  appearance(colors) {if (view) view.dispatch({effects: appearance.reconfigure(theme(colors))});},
  command(name, value) {
    if (!view) return;
    if (name === 'focus') {view.focus(); return;}
    if (pendingSave || formatting) return;
    if (name === 'save') {pendingSave = true; saveAttempts = 0; snapshot(); return;}
    if (isComposing()) return;
    if (name === 'language') {
      config.language = detectLanguage(value, view.state.doc.sliceString(0, 256));
      view.dispatch({effects: languageMode.reconfigure(languageExtension(config.language))});
      view.dispatch(setDiagnostics(view.state, []));
      emit('language', {message: config.language}); validateLater(); return;
    }
    if (name === 'undo') undo(view);
    if (name === 'redo') redo(view);
    if (name === 'search') openSearchPanel(view);
    if (name === 'complete') startCompletion(view);
    if (name === 'error') nextDiagnostic(view);
    if (name === 'insert' && !config.readOnly && view.state.doc.length + value.length <= MAX_LENGTH) {
      view.dispatch(view.state.replaceSelection(value));
    }
    if (name === 'format' && !config.readOnly && config.language === 'json') {
      if (worker) {
        formatting = true; emit('busy', {message:'true'});
        worker.postMessage({kind:'format', revision, text:view.state.doc.toString()});
      } else emit('notice', {message:'格式化不可用，请检查系统 WebView。'});
    }
    emit('status', {dirty, length: view.state.doc.length});
  },
};
window.addEventListener('error', event => emit('notice', {message: `编辑器错误：${event.message}`}));
emit('boot');
