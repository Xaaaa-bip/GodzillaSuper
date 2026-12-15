@echo off
rem Build the C# inline shellcode module (thread / callback / memmap).
rem Framework 2.0 csc on purpose: the assembly must load on old CLR hosts,
rem so no var / lambda / auto-property / LINQ.
set FX=C:\Windows\Microsoft.NET\Framework\v2.0.50727
"%FX%\csc.exe" /nologo /noconfig /r:System.dll /target:library /filealign:512 /optimize+ /out:"%~dp0..\assets\InlineLoader.dll" "%~dp0InlineLoader.cs"
