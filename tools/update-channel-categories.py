"""Refresh the bundled category lookup from the public-domain iptv-org database."""
import json
import re
import unicodedata
from pathlib import Path
from urllib.request import urlopen

SOURCE = 'https://iptv-org.github.io/api/channels.json'
ROOT = Path(__file__).resolve().parents[1]
DEST = ROOT / 'core/network/src/main/assets/channel-categories.tsv'


def supported_tags():
    # Read the runtime mapping so refreshing the snapshot follows the same category rules.
    model = ROOT / 'core/model/src/main/kotlin/dev/strix/core/model/ChannelCategory.kt'
    mapping = model.read_text().split('private val iptvMap:', 1)[1].split('mapOf(', 1)[1].split(')', 1)[0]
    tags = set()
    for entry in mapping.strip().splitlines():
        match = re.fullmatch(r'"([a-z]+)" to [A-Za-z]+,?', entry.strip())
        if not match:
            raise ValueError(f'Unrecognized category mapping: {entry}')
        tags.add(match[1])
    if not tags:
        raise ValueError('The category mapping is empty')
    return tags


with urlopen(SOURCE, timeout=30) as response:
    channels = json.load(response)

rows = {}
for channel in channels:
    identifier = channel['id']
    categories = channel['categories']
    if categories and identifier:
        assert not any(c in identifier for c in '\r\n\t')
        assert all(category.isascii() and category.isalpha() for category in categories)
        identifier = re.sub('[^a-z0-9]', '', unicodedata.normalize('NFD', identifier).lower())
        if identifier:
            rows[identifier] = ','.join(categories)
supported = supported_tags()
rows = {key: value for key, value in rows.items() if supported.intersection(value.split(','))}
if not rows:
    raise ValueError('The upstream category list is empty')
DEST.write_text(''.join(f'{key}\t{rows[key]}\n' for key in sorted(rows)), encoding='ascii')
