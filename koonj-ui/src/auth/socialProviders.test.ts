import { describe, expect, it } from 'vitest'
import { configuredProviders } from './keycloak'

describe('configured social providers', () => {
  it('hides the shortcuts when nothing is configured', () => {
    expect(configuredProviders(undefined, undefined)).toEqual([])
    expect(configuredProviders([], 'google,github')).toEqual([])
  })
  it('accepts known aliases from runtime config before the build default', () => {
    expect(configuredProviders(['GitHub', 'okta'], 'google')).toEqual(['github'])
    expect(configuredProviders(undefined, ' google , github ')).toEqual(['google', 'github'])
  })
})
