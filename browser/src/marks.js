// A mark is the number of a key, written in characters a browser does not draw, in front of its text.
const DIGITS = ['\u200B', '\u200C', '\u200D']
const EDGE = '\u2060'
const MARK = /\u2060([\u200B\u200C\u200D]+)\u2060/g

/** Gives each key shown a number, and finds the keys back from the numbers a text carries. */
export class Marks {
  #entries = []
  #numbers = new Map()

  /** `text` with the mark of `entry` (`{ namespace, key, locale }`) in front. */
  mark(text, entry) {
    const id = JSON.stringify([entry.namespace, entry.key, entry.locale])
    let number = this.#numbers.get(id)
    if (number === undefined) {
      number = this.#entries.push(entry) - 1
      this.#numbers.set(id, number)
    }
    const digits = number.toString(DIGITS.length).replace(/\d/g, digit => DIGITS[digit])
    return EDGE + digits + EDGE + text
  }

  /** The keys of every mark in `text`, each once, in order: a key passed as a variable of another gives both. */
  read(text) {
    const found = new Set()
    for (const [, digits] of text.matchAll(MARK)) {
      const number = parseInt(digits.replace(/./g, char => DIGITS.indexOf(char)), DIGITS.length)
      if (this.#entries[number]) found.add(this.#entries[number])
    }
    return [...found]
  }
}

/** `text` as the translation file has it. */
export const withoutMarks = text => text.replace(MARK, '')
