#!/usr/bin/env python3
"""Create Android app icons from the Restim favicon SVG."""

import struct
import zlib
import math
import os

def create_png(filename, width, height, draw_fn):
    """Create a PNG file with the given dimensions and drawing function."""
    pixels = bytearray(width * width)  # Square image
    draw_fn(pixels)
    
    def png_chunk(chunk_type, data):
        chunk_len = struct.pack('>I', len(data))
        chunk_crc = struct.pack('>I', zlib.crc32(chunk_type + data) & 0xffffffff)
        return chunk_len + chunk_type + data + chunk_crc
    
    signature = b'\x89PNG\r\n\x1a\n'
    ihdr_data = struct.pack('>IIBBBBB', width, height, 8, 2, 0, 0, 0)
    ihdr = png_chunk(b'IHDR', ihdr_data)
    
    raw_data = b''
    for y in range(height):
        raw_scanline = b'\x00' + bytes(pixels[y*width:(y+1)*width])
        raw_data += zlib.compress(raw_scanline, 9)
    
    idat = png_chunk(b'IDAT', raw_data)
    iend = png_chunk(b'IEND', b'')
    
    with open(filename, 'wb') as f:
        f.write(signature + ihdr + idat + iend)

def draw_restim_logo(pixels):
    """Draw the Restim logo based on favicon.svg."""
    w = int(math.sqrt(len(pixels)))
    
    # Based on SVG coordinates (viewBox 0-100mm, circles at specific positions)
    # Simplified: draw 3 overlapping circles
    cx1, cy1 = 25, 75   # Top-left red circle center
    cx2, cy2 = 75, 75   # Top-right red circle center  
    cx3, cy3 = 50, 50   # Center black circle center
    
    bg_color = 255       # White background
    red_color = 220      # Red (slightly darker for better visibility)
    black_color = 40     # Black (not pure black for contrast)
    
    for y in range(w):
        for x in range(w):
            idx = y * w + x
            
            # Background
            pixels[idx] = bg_color
            
            # Circle parameters (scaled for different sizes)
            r1 = int(24 * 0.75)   # Outer radius
            r1_inner = int(20 * 0.75)  # Inner radius
            
            dx, dy = x - cx1, y - cy1
            dist1 = math.sqrt(dx*dx + dy*dy)
            if dist1 <= r1:
                if dist1 > r1_inner:
                    pixels[idx] = 255  # White border
                else:
                    pixels[idx] = red_color
            
            r2 = int(24 * 0.75)
            dx, dy = x - cx2, y - cy2
            dist2 = math.sqrt(dx*dx + dy*dy)
            if dist2 <= r2:
                if dist2 > r2 - 8:
                    pixels[idx] = 255  # White border
                else:
                    pixels[idx] = red_color
            
            r3 = int(16 * 0.75)
            dx, dy = x - cx3, y - cy3
            dist3 = math.sqrt(dx*dx + dy*dy)
            if dist3 <= r3:
                if dist3 > r3 - 4:
                    pixels[idx] = 255  # White border
                else:
                    pixels[idx] = black_color

# Create icons in different sizes
sizes = [
    ("app/src/main/res/mipmap-mdpi", 48),
    ("app/src/main/res/mipmap-hdpi", 72),
    ("app/src/main/res/mipmap-xhdpi", 96),
    ("app/src/main/res/mipmap-xxhdpi", 144),
    ("app/src/main/res/mipmap-xxxhdpi", 192),
]

base_path = "/f/trae_workspace/restim-mobile"

for dir_path, size in sizes:
    output_path = f"{base_path}/{dir_path}/icon.png"
    print(f"Creating {output_path} ({size}x{size})...")
    os.makedirs(os.path.dirname(output_path), exist_ok=True)
    create_png(output_path, size, size, draw_restim_logo)
    
print("All PNG icons created successfully!")

# Create adaptive icon resources
vector_fg = '''<?xml version="1.0" encoding="utf-8"?>
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="108dp"
    android:height="108dp"
    android:viewportWidth="108"
    android:viewportHeight="108">
    <circle
        android:fillColor="#FFFFFF"
        android:strokeWidth="6"
        android:strokeColor="#FFFFFF"
        android:innerRadiusRatio="2.5"
        android:radius="42"
        android:centerX="54"
        android:centerY="54"/>
    <circle
        android:fillColor="#DD0000"
        android:strokeWidth="6"
        android:strokeColor="#FFFFFF"
        android:innerRadiusRatio="2.5"
        android:radius="18"
        android:centerX="36"
        android:centerY="84"/>
    <circle
        android:fillColor="#DD0000"
        android:strokeWidth="6"
        android:strokeColor="#FFFFFF"
        android:innerRadiusRatio="2.5"
        android:radius="18"
        android:centerX="72"
        android:centerY="84"/>
    <circle
        android:fillColor="#282828"
        android:strokeWidth="6"
        android:strokeColor="#FFFFFF"
        android:innerRadiusRatio="2.5"
        android:radius="16"
        android:centerX="54"
        android:centerY="54"/>
</vector>'''

vector_bg = '''<?xml version="1.0" encoding="utf-8"?>
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="108dp"
    android:height="108dp"
    android:viewportWidth="108"
    android:viewportHeight="108">
    <path
        android:fillColor="#FFFFFF"
        android:pathData="M54,54m-54,0a54,54 0,1 1,108 0a54,54 0,1 1,-108 0"/>
</vector>'''

os.makedirs("/f/trae_workspace/restim-mobile/app/src/main/res/mipmap-anydpi-v26", exist_ok=True)

with open(f"{base_path}/app/src/main/res/mipmap-anydpi-v26/ic_launcher_foreground.xml", "w") as f:
    f.write(vector_fg)

with open(f"{base_path}/app/src/main/res/mipmap-anydpi-v26/ic_launcher_background.xml", "w") as f:
    f.write(vector_bg)

print("Adaptive icon vectors created!")
