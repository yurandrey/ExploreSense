layout (location = 0) in vec2 v_colorTexCoords;

layout (location = 0) out vec4 v_FragColor;

layout (binding = 0) uniform UBO
{
  float u_opacity;
  float u_invertV;
  float u_displayColorMode;
};

layout (binding = 1) uniform sampler2D u_colorTex;

void main()
{
  vec4 finalColor = texture(u_colorTex, v_colorTexCoords);
  // Preserve ordinary texture draws; apply the transform only at final composition.
  if (u_displayColorMode > 0.5)
  {
    float luminance = dot(finalColor.rgb, vec3(0.2126, 0.7152, 0.0722));
    if (u_displayColorMode < 1.5)
      finalColor.rgb = vec3(0.70 * luminance, 0.0, 0.0);
    else
    {
      // Keep near-white light map details and near-black dark map details
      // separated instead of clipping the majority of the background together.
      float pivot = u_displayColorMode < 2.5 ? 0.90 : 0.12;
      float delta = 0.90 * (luminance - pivot);
      finalColor.rgb = clamp(finalColor.rgb + vec3(delta), 0.0, 1.0);
    }
  }
  finalColor.a *= u_opacity;
  v_FragColor = finalColor;
}
