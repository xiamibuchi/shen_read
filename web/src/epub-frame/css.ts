import { generate, ident, parse, walk, type CssNode, type Url, type StringNode, type WalkContext, type ListItem, type List } from 'css-tree';

type Resolve = (reference: string, base: string, kind: 'css' | 'asset', depth: number) => Promise<string | undefined>;
const forbiddenFunctions = new Set(['expression', 'paint', 'element', '-moz-element', 'src', 'attr']);
const forbiddenRules = new Set(['charset', 'document', '-moz-document', 'namespace', 'property']);

/** Parse every declaration, URL and import with CSS Tree. Unknown/unparsed syntax fails closed. */
export async function sanitizeCss(source: string, base: string, resolve: Resolve, inline = false, depth = 0): Promise<string> {
  if (source.length > 1024 * 1024 || depth > 8) throw new Error('样式资源超过当前章限制');
  const tree = parse(source, { context: inline ? 'declarationList' : 'stylesheet', parseCustomProperty: true,
    onParseError: error => { throw error; } });
  const references: { node: Url | StringNode; value: string; kind: 'css' | 'asset' }[] = [];
  const remove: (() => void)[] = [];
  let count = 0;
  walk(tree, {
    enter(this: WalkContext, node: CssNode, item: ListItem<CssNode>, list: List<CssNode>) {
      if (++count > 40_000) throw new Error('样式结构过于复杂');
      if (node.type === 'Raw') throw new Error('样式包含无法安全解析的语法');
      if (node.type === 'Declaration' && ['behavior', '-moz-binding'].includes(ident.decode(node.property).toLowerCase())) {
        if (item && list) remove.push(() => list.remove(item)); return this.skip;
      }
      if (node.type === 'Atrule' && forbiddenRules.has(ident.decode(node.name).toLowerCase())) {
        if (item && list) remove.push(() => list.remove(item)); return this.skip;
      }
      if (node.type === 'Function' && forbiddenFunctions.has(ident.decode(node.name).toLowerCase())) throw new Error('样式函数不受支持');
      if (node.type === 'Url') references.push({ node, value: node.value, kind: this.atrule?.name.toLowerCase() === 'import' ? 'css' : 'asset' });
      if (node.type === 'String') {
        const prelude = this.atrule?.prelude;
        const imported = this.atrule?.name.toLowerCase() === 'import' && prelude?.type === 'AtrulePrelude' && prelude.children.first === node;
        const image = this.function && ['image-set', '-webkit-image-set', 'image'].includes(ident.decode(this.function.name).toLowerCase());
        if (imported || image) references.push({ node, value: node.value, kind: imported ? 'css' : 'asset' });
      }
    },
  });
  remove.forEach(action => action());
  for (const reference of references) {
    // CSS Tree has already decoded CSS escapes in URL/String values. The publication resolver
    // validates namespace membership again; no raw network URL reaches the rendered stylesheet.
    reference.node.value = await resolve(reference.value, base, reference.kind, depth + 1) || 'about:blank';
  }
  return generate(tree as CssNode);
}
