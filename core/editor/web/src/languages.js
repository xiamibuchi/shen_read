import {StreamLanguage} from '@codemirror/language';
import {json} from '@codemirror/lang-json';
import {javascript} from '@codemirror/lang-javascript';
import {html} from '@codemirror/lang-html';
import {css} from '@codemirror/lang-css';
import {xml} from '@codemirror/lang-xml';

export function detectLanguage(language, text) {
  if (language !== 'auto') return language;
  const start = text.slice(0, 256).trimStart();
  if (/^[\[{]/.test(start)) return 'json';
  if (/^<\?xml|^<(rss|feed|rdf:RDF)\b/i.test(start)) return 'xml';
  if (/^@js:|^<js>/i.test(start)) return 'rule';
  if (/^<(?:!doctype\b|\/?[A-Za-z][\w:-]*[\s>/])/i.test(start)) return 'html';
  return 'text';
}

const rule = StreamLanguage.define({
  token(stream) {
    if (stream.eatSpace()) return null;
    if (stream.match(/@(?:js|webjs|css|xpath|json):|<\/?js>|@(?:put|get):|\{\{|\}\}|##|&&|\|\||%%/i)) return 'keyword';
    if (stream.match(/\$\d+|\$\.|@[\w-]+/)) return 'variableName';
    if (stream.match(/"(?:[^"\\]|\\.)*"|'(?:[^'\\]|\\.)*'/)) return 'string';
    if (stream.match(/\d+/)) return 'number';
    if (stream.match(/[()[\]{}=<>!+*?\\/:]/)) return 'operator';
    stream.next(); return null;
  },
});
const regex = StreamLanguage.define({
  token(stream) {
    if (stream.match(/\\./)) return 'escape';
    if (stream.match(/\[(?:[^\]\\]|\\.)*\]/)) return 'string';
    if (stream.match(/[$^*+?{}()|.]/)) return 'operator';
    stream.next(); return null;
  },
});
export function languageExtension(name) {
  switch (name) {
    case 'json': return json();
    case 'javascript': return javascript();
    case 'html': return html();
    case 'css': return css();
    case 'xml': return xml();
    case 'rule': return rule;
    case 'regex': return regex;
    default: return [];
  }
}
