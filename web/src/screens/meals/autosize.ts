/** Grows a textarea with its content. The parameter is the bound value, so programmatic changes resize too. */
export function autosize(node: HTMLTextAreaElement, _value?: string) {
  const fit = () => {
    node.style.height = 'auto';
    node.style.height = `${node.scrollHeight + 2}px`;
  };
  queueMicrotask(fit);
  node.addEventListener('input', fit);
  return {
    update: () => queueMicrotask(fit),
    destroy: () => node.removeEventListener('input', fit),
  };
}
