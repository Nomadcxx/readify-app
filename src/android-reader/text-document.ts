/**
 * Shows plain text as a title and one paragraph per blank-line block, replacing
 * whatever was there. Returns the readable root, which leaves out the title.
 * Text is only ever set through textContent, so it is never parsed as markup.
 */
export function renderText(doc: Document, title: string, text: string): Element {
  const heading = doc.createElement('h1');
  heading.textContent = title;

  const root = doc.createElement('div');
  for (const block of text.replace(/\r\n?/g, '\n').split(/\n\s*\n/)) {
    if (!block.trim()) continue;
    const paragraph = doc.createElement('p');
    paragraph.textContent = block.trim();
    root.appendChild(paragraph);
  }

  doc.body.replaceChildren(heading, root);
  return root;
}
