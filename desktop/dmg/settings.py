# dmgbuild 的配置：窗口多大、图标摆哪
app = defines["app"]
files = [app]
symlinks = {"Applications": "/Applications"}
icon_locations = {"FreeFerry.app": (180, 196), "Applications": (480, 196)}
background = defines["here"] + "/back.tiff"
icon = defines["here"] + "/../icon.icns"
window_rect = ((240, 180), (660, 440))
default_view = "icon-view"
icon_size = 112
text_size = 13
format = "ULMO"
filesystem = "HFS+"
