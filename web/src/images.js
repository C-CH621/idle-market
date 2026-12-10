export async function prepareJpeg(file) {
  if (file.size > 15 * 1024 * 1024 || !['image/jpeg', 'image/png', 'image/webp'].includes(file.type))
    throw new Error('请选择 15 MB 内的 JPEG、PNG 或 WebP 照片。')
  const url = URL.createObjectURL(file)
  try {
    const image = new Image()
    image.src = url
    await image.decode()
    if (image.naturalWidth * image.naturalHeight > 30000000) throw new Error('照片尺寸过大，请先缩小照片。')
    const canvas = document.createElement('canvas')
    const ratio = Math.min(1, 1100 / Math.max(image.naturalWidth, image.naturalHeight))
    canvas.width = Math.max(1, Math.round(image.naturalWidth * ratio))
    canvas.height = Math.max(1, Math.round(image.naturalHeight * ratio))
    const context = canvas.getContext('2d', { alpha: false })
    context.fillStyle = 'white'
    context.fillRect(0, 0, canvas.width, canvas.height)
    context.drawImage(image, 0, 0, canvas.width, canvas.height)
    const jpeg = canvas.toDataURL('image/jpeg', 0.72)
    if (jpeg.length > 300000) throw new Error('照片过于复杂，请尝试裁剪后重新上传。')
    return jpeg
  } finally {
    URL.revokeObjectURL(url)
  }
}
