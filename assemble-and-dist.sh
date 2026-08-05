#!/bin/bash
set -e

ROOT_DIR="$(cd "$(dirname "$0")" && pwd)"
DIST_DIR="$ROOT_DIR/distribution"
BUILD_DIR="$ROOT_DIR/build/plugins"
POSTINSTALL_TEMPLATE="$DIST_DIR/animal/postinstall.js"

# ---------------- helpers ----------------
compute_md5() {
    if command -v md5sum &>/dev/null; then
        md5sum "$1" | awk '{print $1}'
    elif command -v md5 &>/dev/null; then
        md5 -q "$1"
    else
        echo "ERROR: no md5/md5sum found" >&2
        exit 1
    fi
}

# ---------------- step 1: build ----------------
echo "============================================"
echo " Step 1/3: assembleAllPlugins"
echo "============================================"
cd "$ROOT_DIR"
./gradlew assembleAllPlugins

echo ""
echo "============================================"
echo " Step 2/3: distribute plugins"
echo "============================================"

mkdir -p "$DIST_DIR"

for plugin_dir in "$BUILD_DIR"/*/; do
    plugin_id=$(basename "$plugin_dir")
    # 实际 zip 文件名带版本号，用通配符匹配
    zip_path=$(ls "$plugin_dir/${plugin_id}-"*.zip 2>/dev/null | head -1)

    if [ -z "$zip_path" ] || [ ! -f "$zip_path" ]; then
        echo "[WARN]  $plugin_id — no zip found in build output, skip"
        continue
    fi

    dist_plugin_dir="$DIST_DIR/$plugin_id"
    pkg_json="$dist_plugin_dir/package.json"
    postinstall="$dist_plugin_dir/postinstall.js"
    new_md5=$(compute_md5 "$zip_path")

    # ---------- existing plugin ----------
    if [ -f "$pkg_json" ] && [ -f "$postinstall" ]; then
        current_version=$(node -p "require('$pkg_json').version" 2>/dev/null || echo "")
        if [ -z "$current_version" ]; then
            echo "[WARN]  $plugin_id — cannot read version from package.json, skip"
            continue
        fi

        old_zip="$dist_plugin_dir/${plugin_id}-${current_version}.zip"
        if [ -f "$old_zip" ]; then
            old_md5=$(compute_md5 "$old_zip")
            if [ "$new_md5" = "$old_md5" ]; then
                echo "[SKIP]  $plugin_id v$current_version (unchanged)"
                continue
            fi
        fi

        # bump patch version
        IFS='.' read -r major minor patch <<< "$current_version"
        new_patch=$((patch + 1))
        new_version="${major}.${minor}.${new_patch}"

        echo "[BUMP]  $plugin_id  $current_version -> $new_version"

        node -e "
            const fs = require('fs');
            const pkg = require('$pkg_json');
            pkg.version = '$new_version';
            fs.writeFileSync('$pkg_json', JSON.stringify(pkg, null, 2) + '\n');
        "
    else
        # ---------- new plugin ----------
        mkdir -p "$dist_plugin_dir"
        new_version="1.0.0"

        echo "[NEW]   $plugin_id v$new_version"

        cp "$POSTINSTALL_TEMPLATE" "$postinstall"

        node -e "
            const fs = require('fs');
            const pkg = {
                name: '@omeps/$plugin_id',
                version: '$new_version',
                description: 'Erii $plugin_id plugin',
                scripts: { postinstall: 'node postinstall.js' },
                dependencies: { 'adm-zip': '^0.5.16' },
                files: ['*.zip', 'postinstall.js'],
                author: 'spcookie',
                license: 'MIT',
                repository: {
                    type: 'git',
                    url: 'git+https://github.com/spcookie/oh-my-erii-plugins.git',
                    directory: 'oh-my-erii-plugins/distribution/$plugin_id'
                },
                bugs: { url: 'https://github.com/spcookie/oh-my-erii-plugins/issues' },
                homepage: 'https://github.com/spcookie/oh-my-erii-plugins#readme',
                publishConfig: { access: 'public' },
                keywords: ['erii', 'plugin', '$plugin_id']
            };
            fs.writeFileSync('$pkg_json', JSON.stringify(pkg, null, 2) + '\n');
        "
    fi

    # copy versioned zip
    versioned_zip="$dist_plugin_dir/${plugin_id}-${new_version}.zip"
    cp "$zip_path" "$versioned_zip"
    echo "        -> ${plugin_id}-${new_version}.zip"
done

echo ""
echo "============================================"
echo " Step 3/3: summary"
echo "============================================"
echo ""
echo "Distribution layout:"
for d in "$DIST_DIR"/*/; do
    name=$(basename "$d")
    if [ -f "$d/package.json" ]; then
        ver=$(node -p "require('$d/package.json').version" 2>/dev/null || echo "?")
        printf "  %-22s v%s\n" "$name" "$ver"
    fi
done
echo ""
echo "Done."
