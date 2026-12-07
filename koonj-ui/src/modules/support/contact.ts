/** Where people reach the Koonj team. Used by the Support and Billing pages. */
export const supportEmail = 'atmenterprise23@gmail.com'
export const issuesUrl = 'https://github.com/atmenterprise/koonj-cli/issues'

/** `mailto:` link; spaces are encoded as %20 because mail clients show `+` literally. */
export const mailto = (fields: Record<string, string>) =>
  `mailto:${supportEmail}?` + new URLSearchParams(fields).toString().replaceAll('+', '%20')
