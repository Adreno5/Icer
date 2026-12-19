"""Start the unified Icer lab in a native WebView2 window, without an HTTP listener."""
import argparse
import json
import os
from pathlib import Path
import platform
import sys
import traceback

from resources import DEFAULT, prepare


def open_window(site: Path, smoke: Path | None, screen: str):
    import clr
    from webview.util import interop_dll_path
    clr.AddReference('System.Windows.Forms')
    clr.AddReference('System.Drawing')
    for lib in ('Core', 'WinForms'):
        clr.AddReference(interop_dll_path('Microsoft.Web.WebView2.' + lib + '.dll'))
    arch = 'arm64' if platform.machine().lower() == 'arm64' else 'x64' if sys.maxsize > 2**32 else 'x86'
    os.environ['PATH'] += ';' + interop_dll_path('win-' + arch)
    from System.Drawing import Size, Color
    from System.Threading import Thread, ThreadStart, ApartmentState
    from System.Windows.Forms import Application, Form, DockStyle, FormStartPosition, Screen, Timer
    from System.IO import File
    from Microsoft.Web.WebView2.WinForms import CoreWebView2CreationProperties, WebView2
    from Microsoft.Web.WebView2.Core import CoreWebView2HostResourceAccessKind as Access
    from Microsoft.Web.WebView2.Core import CoreWebView2CapturePreviewImageFormat as ImageFormat

    errors = []
    host = 'icer.localhost'
    home = 'https://' + host + '/index.html'

    def run():
        try:
            Application.EnableVisualStyles()
            form = Form()
            form.Text = 'Icer  ·  冰船实验场  /  Minecraft 26.3'
            form.StartPosition = FormStartPosition.CenterScreen
            area = Screen.PrimaryScreen.WorkingArea
            form.MinimumSize = Size(980, 640)
            form.Size = Size(min(area.Width, 1536), min(area.Height, 960))
            view = WebView2()
            view.DefaultBackgroundColor = Color.FromArgb(15, 22, 31)
            view.Dock = DockStyle.Fill
            props = CoreWebView2CreationProperties()
            props.UserDataFolder = str(site.parent / ('wv2-test' if smoke else 'wv2'))
            props.AdditionalBrowserArguments = '--disable-features=ElasticOverscroll'
            view.CreationProperties = props
            view.AllowExternalDrop = False
            form.Controls.Add(view)
            timer = Timer()
            timer.Interval = 150
            watch = {'ticks': 0, 'capture': None, 'file': None}
            if smoke:
                form.Opacity = 0.01
                form.ShowInTaskbar = False

            def navigation(sender, args):
                if args.Uri.split('#')[0].split('?')[0] != home:
                    args.Cancel = True

            def received(sender, args):
                if not smoke or watch['capture'] is not None:
                    return
                status = json.loads(args.WebMessageAsJson)
                if status.get('test') != 'icer-window':
                    return
                print(json.dumps(status, ensure_ascii=False), flush=True)
                if status.get('error'):
                    errors.append(status['error'])
                watch['file'] = File.Create(str(smoke))
                watch['capture'] = sender.CapturePreviewAsync(ImageFormat.Png, watch['file'])

            def tick(sender, args):
                watch['ticks'] += 1
                cap = watch['capture']
                if cap is not None and cap.IsCompleted:
                    watch['file'].Dispose()
                    if cap.IsFaulted:
                        errors.append(str(cap.Exception))
                    form.Close()
                elif watch['ticks'] >= 400:
                    errors.append('WebView2 自检超时')
                    form.Close()

            def initialized(sender, args):
                try:
                    if not args.IsSuccess:
                        raise RuntimeError(str(args.InitializationException))
                    core = view.CoreWebView2
                    opts = core.Settings
                    opts.AreDefaultContextMenusEnabled = False
                    opts.IsSwipeNavigationEnabled = False
                    opts.AreBrowserAcceleratorKeysEnabled = False
                    opts.IsStatusBarEnabled = False
                    opts.IsPinchZoomEnabled = False
                    opts.IsZoomControlEnabled = False
                    opts.AreHostObjectsAllowed = False
                    opts.IsWebMessageEnabled = bool(smoke)
                    core.SetVirtualHostNameToFolderMapping(host, str(site), Access.Deny)
                    core.NavigationStarting += navigation
                    if smoke:
                        core.WebMessageReceived += received
                        print('WebView2', core.Environment.BrowserVersionString, 'menu',
                              opts.AreDefaultContextMenusEnabled, 'swipe', opts.IsSwipeNavigationEnabled,
                              'shortcuts', opts.AreBrowserAcceleratorKeysEnabled, flush=True)
                    query = '?v=' + str((site / 'index.html').stat().st_mtime_ns)
                    core.Navigate(home + query + ('&windowTest=1&screen=' + screen if smoke else ''))
                except Exception:
                    errors.append(traceback.format_exc())
                    form.Close()

            view.CoreWebView2InitializationCompleted += initialized
            form.Shown += lambda *_: view.EnsureCoreWebView2Async(None)
            if smoke:
                timer.Tick += tick
                timer.Start()
            Application.Run(form)
            timer.Dispose()
            view.Dispose()
            form.Dispose()
        except Exception:
            errors.append(traceback.format_exc())

    ui = Thread(ThreadStart(run))
    ui.SetApartmentState(ApartmentState.STA)
    ui.Start()
    ui.Join()
    if errors:
        raise RuntimeError('\n'.join(errors))


def main():
    import ctypes
    ctypes.windll.user32.SetProcessDpiAwarenessContext(-4)
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--minecraft', type=Path, default=DEFAULT)
    parser.add_argument('--version')
    parser.add_argument('--smoke', type=Path, help='Capture the integrated self-test window and exit.')
    parser.add_argument('--screen', choices=['overview','side','build','plan','water','narrow'], default='overview')
    args = parser.parse_args()
    site = Path(os.environ['LOCALAPPDATA']) / 'Icer' / ('test-site' if args.smoke else 'site')
    prepare(site, args.minecraft, args.version)
    open_window(site, args.smoke.resolve() if args.smoke else None, args.screen)


if __name__ == '__main__':
    try:
        main()
    except Exception as exc:
        if sys.stderr is not None:
            raise
        import ctypes
        ctypes.windll.user32.MessageBoxW(0, str(exc), 'Icer · WebView2 启动失败', 16)
