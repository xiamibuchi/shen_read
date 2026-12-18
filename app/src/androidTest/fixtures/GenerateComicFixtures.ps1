$ErrorActionPreference='Stop'
Add-Type -AssemblyName System.Drawing
Add-Type -TypeDefinition @'
using System;
using System.IO;
using System.Text;
using System.Collections.Generic;
public static class ComicFixtures {
  public static uint Crc(byte[] bytes) {
    uint crc=0xffffffff;
    foreach(byte b in bytes) { crc^=b; for(int i=0;i<8;i++) crc=(crc>>1)^((crc&1)!=0?0xedb88320:0); }
    return crc^0xffffffff;
  }
  static void Header(BinaryWriter output, byte type, ushort flags, Action<BinaryWriter> body) {
    using(var stream=new MemoryStream()) {
      using(var w=new BinaryWriter(stream,Encoding.UTF8,true)) {
        w.Write(type); w.Write(flags); w.Write((ushort)0); body(w);
        stream.Position=3; w.Write((ushort)(stream.Length+2));
      }
      byte[] bytes=stream.ToArray(); output.Write((ushort)Crc(bytes)); output.Write(bytes);
    }
  }
  // Test-only encoder for uncompressed RAR4 records. No archive decoder is implemented here.
  public static void Rar4(string directory,string output) {
    using(var w=new BinaryWriter(File.Create(output))) {
      w.Write(new byte[]{82,97,114,33,26,7,0});
      Header(w,0x73,0,x=>{x.Write((ushort)0); x.Write((uint)0);});
      foreach(string name in new[]{"10.png","2.png","1.png"}) {
        byte[] data=File.ReadAllBytes(Path.Combine(directory,name)); byte[] fileName=Encoding.ASCII.GetBytes(name);
        Header(w,0x74,0x8000,x=>{
          x.Write((uint)data.Length); x.Write((uint)data.Length); x.Write((byte)3);
          x.Write(Crc(data)); x.Write((uint)0); x.Write((byte)20); x.Write((byte)0x30);
          x.Write((ushort)fileName.Length); x.Write((uint)0x81a4); x.Write(fileName);
        });
        w.Write(data);
      }
      Header(w,0x7b,0,x=>{});
    }
  }
}
'@
$images=Join-Path $PWD 'tmp/comic-fixture-images'
$sharedAssets=Join-Path $PWD 'core/archive/src/androidTest/sharedAssets/archive-fixtures'
New-Item -ItemType Directory -Path $images,$sharedAssets -Force | Out-Null
foreach($pair in @(@('1.png','Magenta'),@('2.png','Lime'),@('10.png','Blue'))) {
  $bitmap=[Drawing.Bitmap]::new(500,1000)
  $g=[Drawing.Graphics]::FromImage($bitmap)
  try { $g.Clear([Drawing.Color]::FromName($pair[1])); $bitmap.Save((Join-Path $images $pair[0]),[Drawing.Imaging.ImageFormat]::Png) } finally { $g.Dispose(); $bitmap.Dispose() }
}
[ComicFixtures]::Rar4($images,(Join-Path $sharedAssets 'pages.rar'))
Push-Location $images
try {
  foreach($row in @(@('pages-solid.7z','-ms=on'),@('pages-random.7z','-ms=off'),@('pages-encrypted.7z','-pfixture-password'),@('pages-encrypted-header.7z','-pfixture-password'))) {
    $extra=if($row[0] -eq 'pages-encrypted-header.7z') { '-mhe=on' } else { '-mhe=off' }
    & 7z a -t7z '-mx=5' $row[1] $extra (Join-Path $sharedAssets $row[0]) '10.png' '2.png' '1.png' | Out-Null
    if($LASTEXITCODE -ne 0) { throw '7z fixture generation failed' }
  }
} finally { Pop-Location }
Get-ChildItem $sharedAssets | Select-Object Name,Length
