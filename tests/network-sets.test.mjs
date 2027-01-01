import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { test } from 'node:test'

const list = JSON.parse(readFileSync(new URL('../network-sets.json', import.meta.url), 'utf-8'))
const kotlin = readFileSync(new URL('../android/app/src/main/java/app/fontube/HardNetwork.kt', import.meta.url), 'utf-8')

test('the app takes every set of the list, and no option that names a file or an address', () => {
  const option = new RegExp(`^(?:${/OPTION = Regex\("""(.+)"""\)/.exec(kotlin)[1]})$`)
  const isTaken = (set) => set.replaceAll('{sni}', list.name).split(' ').every(part => option.test(part))

  assert.deepEqual(list.sets.filter(set => !isTaken(set)), [])
  assert.equal(new Set(list.sets).size, list.sets.length)
  for (const bad of ['-w file', '-y cache', '-Sw file', '-l /data/x', '-H hosts', '-i 0.0.0.0', '-D', '--pidfile x', '-C 1.2.3.4:1', '-s1 /x', '-P x']) {
    assert.equal(isTaken(bad), false, bad)
  }
})

test('the DNS servers are asked by number: a name would need another DNS', () => {
  for (const address of list.dns) { assert.match(address, /^https:\/\/\d+\.\d+\.\d+\.\d+\/dns-query$/) }
})
