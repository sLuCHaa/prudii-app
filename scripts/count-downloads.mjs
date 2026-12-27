// Sums downloads of installer files over all releases and writes a shields endpoint JSON.
// Usage: node scripts/count-downloads.mjs <owner/repo> <output.json>
import { writeFileSync } from 'node:fs'

const [repo, out] = process.argv.slice(2)
if (!repo || !out) {
  console.error('usage: count-downloads.mjs <owner/repo> <output.json>')
  process.exit(2)
}

const INSTALLER = /(-setup\.exe|\.msi|\.AppImage|\.deb|\.rpm|\.dmg|^prudii-mail-(android|\d+\.\d+\.\d+)\.apk)$/
const headers = { Accept: 'application/vnd.github+json', 'User-Agent': 'download-count' }
if (process.env.GITHUB_TOKEN) headers.Authorization = `Bearer ${process.env.GITHUB_TOKEN}`

let total = 0
for (let page = 1; ; page++) {
  const res = await fetch(`https://api.github.com/repos/${repo}/releases?per_page=100&page=${page}`, { headers })
  if (!res.ok) throw new Error(`GitHub API ${res.status}`)
  const releases = await res.json()
  for (const release of releases) {
    for (const asset of release.assets) {
      if (INSTALLER.test(asset.name)) total += asset.download_count
    }
  }
  if (releases.length < 100) break
}

const badge = { schemaVersion: 1, label: 'downloads', message: total.toLocaleString('en-US'), color: '1a7fd6' }
writeFileSync(out, JSON.stringify(badge) + '\n')
console.log(`${total} installer downloads`)
