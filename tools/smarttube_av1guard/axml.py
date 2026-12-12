"""Minimal binary manifest edits; preserve the original resources.arsc verbatim."""
import struct


def _length(data, pos, utf8):
    if utf8:
        first = data[pos]
        return (((first & 127) << 8) | data[pos+1], pos+2) if first & 128 else (first, pos+1)
    first, = struct.unpack_from('<H', data, pos)
    return ((((first & 32767) << 16) | struct.unpack_from('<H',data,pos+2)[0]),pos+4) if first & 32768 else (first,pos+2)


def _encode_length(value, utf8):
    if utf8:
        if value > 32767: raise ValueError('AXML string too long')
        return bytes([128 | (value >> 8), value & 255]) if value > 127 else bytes([value])
    return struct.pack('<HH',32768 | (value >> 16),value & 65535) if value > 32767 else struct.pack('<H',value)


def patch_manifest(data, old_pkg, new_pkg, label, *, string_replacements=None):
    data = bytearray(data)
    assert struct.unpack_from('<H',data)[0] == 3
    pos = struct.unpack_from('<H',data,2)[0]
    pool_start = None
    while pos < len(data):
        kind, header_size, size = struct.unpack_from('<HHI',data,pos)
        if kind == 1:
            pool_start = pos
            break
        pos += size
    assert pool_start is not None
    count, style_count, flags, strings_start, styles_start = struct.unpack_from('<IIIII',data,pos+8)
    utf8 = bool(flags & 256)
    strings = []
    for idx in range(count):
        off, = struct.unpack_from('<I',data,pos+header_size+idx*4)
        cursor = pos+strings_start+off
        units, cursor = _length(data,cursor,utf8)
        if utf8:
            length,cursor = _length(data,cursor,True)
            text = bytes(data[cursor:cursor+length]).decode('utf-8')
        else:
            text = bytes(data[cursor:cursor+units*2]).decode('utf-16le')
        strings.append(text)
    assert old_pkg in strings
    if string_replacements is None:
        strings = [s.replace(old_pkg,new_pkg,1) if s == old_pkg or s.startswith(old_pkg+'.') else s for s in strings]
    else:
        assert string_replacements.get(old_pkg) == new_pkg
        assert set(string_replacements) <= set(strings)
        strings = [string_replacements.get(s, s) for s in strings]
    label_idx = len(strings)
    strings.append(label)
    offsets = []
    body = bytearray()
    for s in strings:
        offsets.append(len(body))
        encoded = s.encode('utf-8' if utf8 else 'utf-16le')
        units = len(s.encode('utf-16le'))//2
        body += _encode_length(units,utf8)
        if utf8: body += _encode_length(len(encoded),True)
        body += encoded + (b'\0' if utf8 else b'\0\0')
    body += b'\0' * (-len(body) % 4)
    style_offsets = bytes(data[pos+header_size+count*4:pos+header_size+(count+style_count)*4])
    style_data = bytes(data[pos+styles_start:pos+size]) if style_count else b''
    start = header_size + len(strings)*4 + len(style_offsets)
    new_header = bytearray(data[pos:pos+header_size])
    struct.pack_into('<I',new_header,4,start+len(body)+len(style_data))
    # Replacing/adding strings invalidates the sorted-pool flag.
    struct.pack_into('<IIIII',new_header,8,len(strings),style_count,flags & ~1,start,
                     start+len(body) if style_count else 0)
    pool = new_header + struct.pack('<'+'I'*len(offsets),*offsets) + style_offsets + body + style_data
    data[pos:pos+size] = pool
    struct.pack_into('<I',data,4,len(data))
    pos = 8
    labels = 0
    while pos < len(data):
        kind, header_size, size = struct.unpack_from('<HHI',data,pos)
        assert size >= header_size >= 8 and pos+size <= len(data)
        if kind == 0x102:
            ext = pos+16
            name, = struct.unpack_from('<I',data,ext+4)
            if strings[name] == 'application':
                attr_start,attr_size,attr_count = struct.unpack_from('<HHH',data,ext+8)
                for idx in range(attr_count):
                    attr = ext+attr_start+idx*attr_size
                    attr_name, = struct.unpack_from('<I',data,attr+4)
                    if strings[attr_name] == 'label':
                        struct.pack_into('<I',data,attr+8,label_idx)
                        data[attr+15] = 3 # TYPE_STRING
                        struct.pack_into('<I',data,attr+16,label_idx)
                        labels += 1
        pos += size
    assert pos == len(data) and labels == 1
    return bytes(data)
