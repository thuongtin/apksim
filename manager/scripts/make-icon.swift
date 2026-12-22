// Draws the manager's icon: `swift make-icon.swift OUT.icns [PNG_FOLDER]`. build-app.sh runs it.
//
// Three devices side by side with their screens lit, on a dark tile of the macOS icon grid (824 of 1024 points, corner
// radius 185). Up to 32 pixels only the screens are drawn, on whole pixels: rims and shadows would be a blur there.
import AppKit

struct Device { let x, width, height: CGFloat; let light: CGFloat }

func gray(_ white: CGFloat, _ alpha: CGFloat = 1) -> CGColor {
    CGColor(srgbRed: white * 0.97, green: white * 0.985, blue: min(1, white * 1.02), alpha: alpha)
}

func rounded(_ rect: CGRect, _ radius: CGFloat) -> CGPath {
    CGPath(roundedRect: rect, cornerWidth: radius, cornerHeight: radius, transform: nil)
}

func fill(_ context: CGContext, _ path: CGPath, _ top: CGColor, _ bottom: CGColor) {
    context.saveGState()
    context.addPath(path)
    context.clip()
    let gradient = CGGradient(colorsSpace: CGColorSpace(name: CGColorSpace.sRGB), colors: [top, bottom] as CFArray, locations: [0, 1])!
    let box = path.boundingBox
    context.drawLinearGradient(gradient, start: CGPoint(x: 0, y: box.maxY), end: CGPoint(x: 0, y: box.minY), options: [])
    context.restoreGState()
}

func draw(_ context: CGContext, pixels: Int) {
    if pixels <= 32 {
        // In sixteenths of the icon.
        let unit = CGFloat(pixels) / 16
        fill(context, rounded(CGRect(x: unit, y: unit, width: 14 * unit, height: 14 * unit), 3.2 * unit), gray(0.23), gray(0.10))
        for device in [Device(x: 3, width: 2, height: 6, light: 0.66), Device(x: 6, width: 4, height: 8, light: 0.96),
                       Device(x: 11, width: 2, height: 6, light: 0.66)] {
            let rect = CGRect(x: device.x * unit, y: (16 - device.height) / 2 * unit, width: device.width * unit, height: device.height * unit)
            fill(context, rounded(rect, 0.5 * unit), gray(device.light), gray(device.light * 0.88))
        }
        return
    }
    context.scaleBy(x: CGFloat(pixels) / 1024, y: CGFloat(pixels) / 1024)
    let tile = rounded(CGRect(x: 100, y: 100, width: 824, height: 824), 185)
    context.saveGState()
    context.setShadow(offset: CGSize(width: 0, height: -10 * CGFloat(pixels) / 1024), blur: 22 * CGFloat(pixels) / 1024, color: gray(0, 0.35))
    context.addPath(tile)
    context.setFillColor(gray(0.12))
    context.fillPath()
    context.restoreGState()
    fill(context, tile, gray(0.23), gray(0.09))
    // The tile's edge catches the light at the top.
    context.saveGState()
    context.addPath(tile)
    context.clip()
    context.addPath(tile)
    context.setLineWidth(6)
    context.replacePathWithStrokedPath()
    context.clip()
    context.drawLinearGradient(CGGradient(colorsSpace: nil, colors: [gray(1, 0.22), gray(1, 0.03)] as CFArray, locations: [0, 1])!,
                               start: CGPoint(x: 0, y: 924), end: CGPoint(x: 0, y: 100), options: [])
    context.restoreGState()

    for device in [Device(x: 194, width: 156, height: 340, light: 0.62), Device(x: 386, width: 252, height: 470, light: 0.96),
                   Device(x: 674, width: 156, height: 340, light: 0.62)] {
        let body = CGRect(x: device.x, y: 512 - device.height / 2, width: device.width, height: device.height)
        let radius: CGFloat = device.width > 200 ? 44 : 34
        context.saveGState()
        context.setShadow(offset: CGSize(width: 0, height: -8 * CGFloat(pixels) / 1024), blur: 24 * CGFloat(pixels) / 1024, color: gray(0, 0.5))
        context.addPath(rounded(body, radius))
        context.setFillColor(gray(0.3))
        context.fillPath()
        context.restoreGState()
        fill(context, rounded(body, radius), gray(0.42), gray(0.27))
        let screen = body.insetBy(dx: 11, dy: 11)
        fill(context, rounded(screen, radius - 11), gray(device.light), gray(device.light * 0.82))
        // The camera.
        context.setFillColor(gray(0.12))
        let camera: CGFloat = device.width > 200 ? 20 : 15
        context.fillEllipse(in: CGRect(x: body.midX - camera / 2, y: screen.maxY - 16 - camera, width: camera, height: camera))
    }
}

func png(_ pixels: Int) -> Data {
    let context = CGContext(data: nil, width: pixels, height: pixels, bitsPerComponent: 8, bytesPerRow: 0,
                            space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)!
    draw(context, pixels: pixels)
    return NSBitmapImageRep(cgImage: context.makeImage()!).representation(using: .png, properties: [:])!
}

let arguments = CommandLine.arguments
guard arguments.count > 1 else { fatalError("usage: make-icon.swift OUT.icns [PNG_FOLDER]") }
let files = FileManager.default
let set = files.temporaryDirectory.appending(path: "apksim-icon-\(getpid()).iconset")
try files.createDirectory(at: set, withIntermediateDirectories: true)
defer { try? files.removeItem(at: set) }
for points in [16, 32, 128, 256, 512] {
    try png(points).write(to: set.appending(path: "icon_\(points)x\(points).png"))
    try png(points * 2).write(to: set.appending(path: "icon_\(points)x\(points)@2x.png"))
}
let tool = try Process.run(URL(filePath: "/usr/bin/iconutil"), arguments: ["-c", "icns", "-o", arguments[1], set.path])
tool.waitUntilExit()
guard tool.terminationStatus == 0 else { fatalError("iconutil failed") }
if arguments.count > 2 {
    for pixels in [1024, 128, 32, 16] { try png(pixels).write(to: URL(filePath: arguments[2]).appending(path: "icon-\(pixels).png")) }
}
