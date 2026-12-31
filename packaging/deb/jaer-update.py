#!/usr/bin/python3 -I
"""User-session updater. Only PackageKit may perform package transactions."""
import os
import select
import subprocess
import sys
import threading

import gi
gi.require_version("PackageKitGlib", "1.0")
from gi.repository import PackageKitGlib as Pk, GLib


def checked(result):
    error = result.get_error_code()
    if error:
        raise RuntimeError(error.get_details())
    if result.get_exit_code() != Pk.ExitEnum.SUCCESS:
        raise RuntimeError("The package manager did not complete the operation.")
    return result


def ignore_progress(*args):
    pass


def find_update(client):
    checked(client.refresh_cache(True, None, ignore_progress, None))
    updates = checked(client.get_updates(0, None, ignore_progress, None))
    for package in updates.get_package_array():
        if (package.get_name() == "jaer" and package.get_arch() == "amd64"
                and package.get_info() != Pk.InfoEnum.BLOCKED):
            return package
    raise RuntimeError("APT has no available jAER upgrade yet. Check your jAER source or try again later.")


def install(client, package, progress=ignore_progress):
    flags = 1 << int(Pk.TransactionFlagEnum.ONLY_TRUSTED)
    checked(client.update_packages(flags, [package.get_id()], None, progress, None))


def main(pid):
    gi.require_version("Gtk", "3.0")
    from gi.repository import Gtk
    parent = os.pidfd_open(pid)
    window = Gtk.Window(title="Update jAER")
    window.set_border_width(24)
    window.connect("delete-event", lambda *_: True)
    status = Gtk.Label(label="Checking for a jAER upgrade…")
    window.add(status)
    window.show_all()

    def ask(message, action):
        dialog = Gtk.MessageDialog(transient_for=window, modal=True, text=message)
        dialog.add_button("Cancel", Gtk.ResponseType.CANCEL)
        dialog.add_button(action, Gtk.ResponseType.OK)
        accepted = dialog.run() == Gtk.ResponseType.OK
        dialog.destroy()
        return accepted

    def finish(error):
        if error:
            dialog = Gtk.MessageDialog(transient_for=window, modal=True,
                                       buttons=Gtk.ButtonsType.CLOSE, text="jAER update did not complete")
            dialog.format_secondary_text(str(error))
            dialog.run()
            dialog.destroy()
        elif ask("jAER has been updated.", "Launch jAER"):
            subprocess.Popen(["/usr/bin/jaer"], start_new_session=True,
                             stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        Gtk.main_quit()
        return False

    def run(operation, done):
        def worker():
            try:
                result = operation()
            except Exception as error:
                GLib.idle_add(finish, error)
            else:
                GLib.idle_add(done, result)
        threading.Thread(target=worker, daemon=True).start()

    def confirm(package):
        if not ask(f"Install jAER {package.get_version()}?\nSave your work first. All windows of this jAER process will close.",
                   "Quit and install"):
            Gtk.main_quit()
            return False
        status.set_text("Waiting for jAER to close, then installing the update…")

        def upgrade():
            print("QUIT", flush=True)
            if not select.select([parent], [], [], 60)[0]:
                raise RuntimeError("jAER is still running. Close it before updating.")
            def progress(info, kind, *_):
                percent = info.get_percentage()
                if kind == Pk.ProgressType.PERCENTAGE and 0 <= percent <= 100:
                    GLib.idle_add(status.set_text, f"Updating jAER… {percent}%")
            install(Pk.Client.new(), package, progress)
        run(upgrade, finish)
        return False

    run(lambda: find_update(Pk.Client.new()), confirm)
    Gtk.main()


if __name__ == "__main__":
    if os.geteuid() == 0 or len(sys.argv) != 2:
        sys.exit("Start the update from jAER as a desktop user.")
    main(int(sys.argv[1]))
