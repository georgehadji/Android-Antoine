/**
 * `text` in pieces of at most `max` characters, for a speech engine that takes so much at once.
 * Pieces end at a sentence end (. ! ? …, after any closing quote) or a line break where they can;
 * a sentence longer than `max` is cut at its last space, or mid-word if it has none.
 * Whitespace inside a piece becomes single spaces; no piece is empty.
 */
export function splitText(text: string, max: number): string[] {
  const sentences = text
    .split(/(?<=[.!?…]["'”’)\]]*)\s+|\s*\n\s*/)
    .map(sentence => sentence.replace(/\s+/g, ' ').trim())
    .filter(Boolean)
    .flatMap(sentence => cut(sentence, max))
  const pieces: string[] = []
  for (const sentence of sentences) {
    const last = pieces.at(-1)
    if (last !== undefined && last.length + 1 + sentence.length <= max) pieces[pieces.length - 1] = `${last} ${sentence}`
    else pieces.push(sentence)
  }
  return pieces
}

function cut(sentence: string, max: number): string[] {
  const parts: string[] = []
  let rest = sentence
  while (rest.length > max) {
    const space = rest.lastIndexOf(' ', max)
    const at = space > 0 ? space : max
    parts.push(rest.slice(0, at))
    rest = rest.slice(at).trimStart()
  }
  return [...parts, rest]
}
