/**
 * Money is handled as integer paise everywhere (₹1 = 100 paise), exactly like the backend.
 * Rupee strings are parsed with a regular expression, never with parseFloat, because binary
 * floating point cannot represent most decimal amounts exactly (0.1 + 0.2 !== 0.3).
 */

const formatter = new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR' })

export function formatPaise(paise: number): string {
  return formatter.format(paise / 100)
}

/** "499" → 49900, "499.5" → 49950, "499.50" → 49950. Returns null for anything else. */
export function parseRupees(input: string): number | null {
  const match = /^(\d{1,7})(?:\.(\d{1,2}))?$/.exec(input.trim())
  if (!match) {
    return null
  }
  const rupees = Number(match[1])
  const paise = Number((match[2] ?? '').padEnd(2, '0'))
  return rupees * 100 + paise
}

/** 49950 → "499.50", for pre-filling an edit form. */
export function paiseToRupeeInput(paise: number): string {
  return `${Math.floor(paise / 100)}.${String(paise % 100).padStart(2, '0')}`
}
