using System;
using System.Collections.Generic;
using System.IO;
using System.Runtime.InteropServices;
using System.Runtime.InteropServices.ComTypes;
using System.Text;

namespace Datacraft.SetupProbe
{
    [ComImport, Guid("00021401-0000-0000-c000-000000000046")]
    internal class ShellLinkObject { }

    // IShellLinkW order is the Windows SDK vtable order; use Unicode all the way to IPersistFile.
    [ComImport, Guid("000214F9-0000-0000-C000-000000000046"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    internal interface IShellLinkW
    {
        [PreserveSig] int GetPath([Out, MarshalAs(UnmanagedType.LPWStr)] StringBuilder value, int capacity, IntPtr data, uint flags);
        void GetIDList(out IntPtr id);
        void SetIDList(IntPtr id);
        void GetDescription([Out, MarshalAs(UnmanagedType.LPWStr)] StringBuilder value, int capacity);
        void SetDescription([MarshalAs(UnmanagedType.LPWStr)] string value);
        void GetWorkingDirectory([Out, MarshalAs(UnmanagedType.LPWStr)] StringBuilder value, int capacity);
        void SetWorkingDirectory([MarshalAs(UnmanagedType.LPWStr)] string value);
        void GetArguments([Out, MarshalAs(UnmanagedType.LPWStr)] StringBuilder value, int capacity);
        void SetArguments([MarshalAs(UnmanagedType.LPWStr)] string value);
        void GetHotkey(out short value);
        void SetHotkey(short value);
        void GetShowCmd(out int value);
        void SetShowCmd(int value);
        void GetIconLocation([Out, MarshalAs(UnmanagedType.LPWStr)] StringBuilder value, int capacity, out int index);
    }

    public static class ShellLink
    {
        [DllImport("kernel32.dll", CharSet = CharSet.Unicode, ExactSpelling = true)]
        private static extern uint GetLongPathNameW(string path, StringBuilder result, uint capacity);

        private static string ExistingLongPath(string path)
        {
            if (String.IsNullOrEmpty(path)) return path;
            var result = new StringBuilder(32768);
            uint length = GetLongPathNameW(path, result, (uint)result.Capacity);
            return length > 0 && length < result.Capacity ? result.ToString() : path;
        }

        public static Dictionary<string, object> Read(string file)
        {
            if (IntPtr.Size != 8) throw new PlatformNotSupportedException("The Setup probe requires x64.");
            var link = new ShellLinkObject();
            try
            {
                ((IPersistFile)link).Load(file, 0);
                var api = (IShellLinkW)link;
                var target = new StringBuilder(32768);
                var work = new StringBuilder(32768);
                var icon = new StringBuilder(32768);
                var arguments = new StringBuilder(32768);
                int status = api.GetPath(target, target.Capacity, IntPtr.Zero, 4); // SLGP_RAWPATH
                Marshal.ThrowExceptionForHR(status);
                if (status != 0 || target.Length == 0) throw new InvalidDataException("The shortcut has no file target.");
                api.GetWorkingDirectory(work, work.Capacity);
                int iconIndex;
                api.GetIconLocation(icon, icon.Capacity, out iconIndex);
                api.GetArguments(arguments, arguments.Capacity);
                return new Dictionary<string, object> {
                    { "target", ExistingLongPath(target.ToString()) },
                    { "work", ExistingLongPath(work.ToString()) },
                    { "icon", ExistingLongPath(icon.ToString()) },
                    { "icon_index", iconIndex },
                    { "arguments", arguments.ToString() }
                };
            }
            finally { Marshal.FinalReleaseComObject(link); }
        }
    }
}
