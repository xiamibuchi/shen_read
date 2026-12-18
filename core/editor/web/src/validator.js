/** Validation never evaluates the document; expensive JSON parsing stays off the UI thread. */
import {format, applyEdits} from 'jsonc-parser';

self.onmessage = ({data: {revision, text, kind}}) => {
  let diagnostics = [];
  let formatted;
  try {
    JSON.parse(text);
    if (kind === 'format') formatted = applyEdits(text, format(text, undefined, {insertSpaces:true, tabSize:2, eol:'\n'}));
  }
  catch (error) {
    const message = String(error.message);
    let position = Number(message.match(/position\s+(\d+)/i)?.[1] ?? -1);
    if (position < 0) position = text.length;
    diagnostics = [{from: Math.min(position, text.length), to: Math.min(position + 1, text.length),
      severity: 'error', message: `JSON 格式无效：${message}`}];
  }
  self.postMessage({revision, diagnostics, kind, formatted});
};
