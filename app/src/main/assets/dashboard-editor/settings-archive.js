"use strict";
// Stored ZIP entries keep already-compressed images intact. Work stays in the browser;
// HAL only handles one bounded image request at a time.
window.HalSettingsArchive = (() => {
  const imageLimit = 8 * 1024 * 1024, jsonLimit = 4 * 1024 * 1024;
  const maxBytes = 20 * imageLimit + jsonLimit + 128 * 1024;
  const encoder = new TextEncoder(), decoder = new TextDecoder("utf-8", { fatal: true });
  const validId = id => typeof id === "string" && /^[0-9a-f-]{36}_[a-zA-Z0-9_-]{1,80}\.(jpg|png|webp)$/.test(id);
  const table = Uint32Array.from({ length: 256 }, (_, value) => {
    for (let bit = 0; bit < 8; bit++) value = value & 1 ? 0xedb88320 ^ (value >>> 1) : value >>> 1;
    return value >>> 0;
  });
  const crc32 = bytes => { let crc = 0xffffffff; for (const byte of bytes) crc = table[(crc ^ byte) & 255] ^ (crc >>> 8); return (crc ^ 0xffffffff) >>> 0; };
  const fail = message => { throw new Error(message); };
  async function create(settings, images) {
    const manifest = settings.uploadedArtwork || [];
    if (manifest.length > 20 || images.size !== manifest.length || manifest.some(image => !validId(image.id))) fail("The uploaded image selection changed. Export again.");
    const entries = [{ name: "hal-settings.json", blob: new Blob([JSON.stringify(settings, null, 2)], { type: "application/json" }) },
      ...manifest.map(image => ({ name: "artwork/" + image.id, blob: images.get(image.id) }))];
    const parts = [], directory = []; let offset = 0;
    for (const entry of entries) {
      if (!entry.blob || entry.blob.size < 1 || entry.blob.size > (entry.name === "hal-settings.json" ? jsonLimit : imageLimit)) fail("An archive file exceeds its limit.");
      const name = encoder.encode(entry.name), crc = crc32(new Uint8Array(await entry.blob.arrayBuffer()));
      const local = new DataView(new ArrayBuffer(30));
      local.setUint32(0, 0x04034b50, true); local.setUint16(4, 20, true); local.setUint16(6, 0x800, true);
      local.setUint16(12, 0x21, true);
      local.setUint32(14, crc, true); local.setUint32(18, entry.blob.size, true); local.setUint32(22, entry.blob.size, true); local.setUint16(26, name.length, true);
      parts.push(local.buffer, name, entry.blob);
      const central = new DataView(new ArrayBuffer(46));
      central.setUint32(0, 0x02014b50, true); central.setUint16(4, 20, true); central.setUint16(6, 20, true); central.setUint16(8, 0x800, true);
      central.setUint16(14, 0x21, true);
      central.setUint32(16, crc, true); central.setUint32(20, entry.blob.size, true); central.setUint32(24, entry.blob.size, true); central.setUint16(28, name.length, true); central.setUint32(42, offset, true);
      directory.push(central.buffer, name); offset += 30 + name.length + entry.blob.size;
    }
    const centralSize = directory.reduce((sum, item) => sum + item.byteLength, 0), end = new DataView(new ArrayBuffer(22));
    end.setUint32(0, 0x06054b50, true); end.setUint16(8, entries.length, true); end.setUint16(10, entries.length, true);
    end.setUint32(12, centralSize, true); end.setUint32(16, offset, true);
    const zip = new Blob([...parts, ...directory, end.buffer], { type: "application/zip" });
    if (zip.size > maxBytes) fail("The archive exceeds HAL's image limits.");
    return zip;
  }
  async function read(file) {
    if (file.size < 22 || file.size > maxBytes) fail("Choose a HAL archive with at most 20 images of 8 MB each.");
    const end = new DataView(await file.slice(-22).arrayBuffer());
    if (end.getUint32(0, true) !== 0x06054b50 || end.getUint16(4, true) || end.getUint16(6, true) || end.getUint16(20, true)) fail("Choose a ZIP archive created by HAL.");
    const count = end.getUint16(10, true), size = end.getUint32(12, true), start = end.getUint32(16, true);
    if (count < 1 || count > 21 || count !== end.getUint16(8, true) || size > 32768 || start + size !== file.size - 22) fail("Invalid HAL archive directory.");
    const bytes = new Uint8Array(await file.slice(start, start + size).arrayBuffer()), view = new DataView(bytes.buffer);
    const entries = new Map(); let position = 0, expectedOffset = 0;
    for (let index = 0; index < count; index++) {
      if (position + 46 > size || view.getUint32(position, true) !== 0x02014b50) fail("Invalid HAL archive entry.");
      const flags = view.getUint16(position + 8, true), method = view.getUint16(position + 10, true), length = view.getUint32(position + 24, true);
      const compressed = view.getUint32(position + 20, true), crc = view.getUint32(position + 16, true), localOffset = view.getUint32(position + 42, true);
      const nameSize = view.getUint16(position + 28, true), extra = view.getUint16(position + 30, true), comment = view.getUint16(position + 32, true);
      if (position + 46 + nameSize + extra + comment > size) fail("Invalid HAL archive filename.");
      const name = decoder.decode(bytes.slice(position + 46, position + 46 + nameSize));
      if (entries.has(name) || flags & ~0x800 || method !== 0 || compressed !== length || localOffset !== expectedOffset || length < 1 ||
        length > (name === "hal-settings.json" ? jsonLimit : imageLimit) || name !== "hal-settings.json" && !(name.startsWith("artwork/") && validId(name.slice(8)))) fail("Unsafe or unsupported HAL archive entry.");
      const local = new DataView(await file.slice(localOffset, localOffset + 30).arrayBuffer());
      if (local.byteLength !== 30 || local.getUint32(0, true) !== 0x04034b50 || local.getUint16(6, true) !== flags || local.getUint16(8, true) !== method ||
        local.getUint32(14, true) !== crc || local.getUint32(18, true) !== length || local.getUint32(22, true) !== length || local.getUint16(26, true) !== nameSize || local.getUint16(28, true)) fail("Invalid HAL archive header.");
      const localName = decoder.decode(await file.slice(localOffset + 30, localOffset + 30 + nameSize).arrayBuffer());
      expectedOffset = localOffset + 30 + nameSize + length;
      if (localName !== name || expectedOffset > start) fail("Invalid HAL archive file bounds.");
      entries.set(name, { blob: file.slice(localOffset + 30 + nameSize, expectedOffset), crc });
      position += 46 + nameSize + extra + comment;
    }
    if (position !== size || expectedOffset !== start || !entries.has("hal-settings.json")) fail("The archive is incomplete.");
    const checked = async entry => {
      if (crc32(new Uint8Array(await entry.blob.arrayBuffer())) !== entry.crc) fail("An archive file is damaged.");
      return entry.blob;
    };
    const settings = JSON.parse(await (await checked(entries.get("hal-settings.json"))).text());
    const manifest = settings.uploadedArtwork || [];
    if (!Array.isArray(manifest) || manifest.length > 20 || new Set(manifest.map(image => image.id)).size !== manifest.length ||
      entries.size !== manifest.length + 1 || manifest.some(image => !validId(image.id) || typeof image.name !== "string" || image.name.length > 160 || !entries.has("artwork/" + image.id))) fail("The archive image list is invalid.");
    return { settings, async images() {
      const result = [];
      for (const image of manifest) {
        const blob = await checked(entries.get("artwork/" + image.id));
        const type = image.id.endsWith(".jpg") ? "image/jpeg" : image.id.endsWith(".png") ? "image/png" : "image/webp";
        const typed = new Blob([blob], { type }), url = URL.createObjectURL(typed);
        try {
          const dimensions = await new Promise((resolve, reject) => { const img = new Image(); img.onload = () => resolve([img.naturalWidth, img.naturalHeight]); img.onerror = () => reject(new Error("An archive image cannot be decoded.")); img.src = url; });
          if (dimensions.some(value => value < 1 || value > 8192)) fail("Archive images must be at most 8192 pixels wide and tall.");
        } finally { URL.revokeObjectURL(url); }
        result.push({ ...image, blob: typed });
      }
      return result;
    } };
  }
  return { create, read, maxBytes };
})();
